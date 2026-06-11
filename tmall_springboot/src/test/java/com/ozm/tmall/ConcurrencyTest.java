package com.ozm.tmall;

import com.ozm.tmall.entity.pojo.*;
import com.ozm.tmall.entity.service.OrderService;
import com.ozm.tmall.entity.service.PaymentTimeoutService;
import com.ozm.tmall.entity.service.PromotionContext;
import com.ozm.tmall.entity.service.SettlementResult;
import org.junit.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * 并发下单、支付/超时竞争、取消后重复回调、叠加优惠拆分、ES 缓存同步 的综合测试。
 */
public class ConcurrencyTest extends BaseTest {

    @Autowired
    PaymentTimeoutService paymentTimeoutService;

    // ========== 1. 并发购物车下单: 有限库存只允许部分成功 ==========

    @Test
    public void testConcurrentCheckout() throws Exception {
        Category cat = createCategory("并发下单分类");
        Product p = createProduct(cat, "限量商品", 100f, 10);
        inventoryService.ensureStockInRedis(p.getId());

        int threads = 10;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch endLatch = new CountDownLatch(threads);
        AtomicInteger successCount = new AtomicInteger(0);
        List<SettlementResult> results = Collections.synchronizedList(new ArrayList<>());

        for (int i = 0; i < threads; i++) {
            final int idx = i;
            executor.submit(() -> {
                try {
                    User user = createUser("concurrentBuyer_" + idx);
                    OrderItem oi = createOrderItem(user, p, 2);

                    Order order = new Order();
                    order.setOrderCode("CONC_" + System.nanoTime() + "_" + idx);
                    order.setCreateDate(new Date());
                    order.setUser(user);
                    order.setStatus(OrderService.waitPay);

                    startGate.await(); // 所有线程同时出发

                    SettlementResult r = orderService.createOrderWithSettlement(
                            order, Collections.singletonList(oi), null);
                    successCount.incrementAndGet();
                    results.add(r);
                } catch (RuntimeException e) {
                    // 库存不足, 预期异常
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    endLatch.countDown();
                }
            });
        }

        startGate.countDown(); // 放行
        endLatch.await(30, TimeUnit.SECONDS);
        executor.shutdown();

        // 10 件库存, 每人买 2 件 → 最多 5 单成功
        assertEquals("应恰好有 5 个下单成功", 5, successCount.get());

        // Redis 可用库存应为 0
        Object available = redisTemplate.opsForValue().get("stock:available:" + p.getId());
        assertEquals(0L, ((Number) available).longValue());

        // Redis 锁定库存应为 10
        Object locked = redisTemplate.opsForValue().get("stock:lock:" + p.getId());
        assertEquals(10L, ((Number) locked).longValue());

        // 清理
        redisTemplate.delete("stock:available:" + p.getId());
        redisTemplate.delete("stock:lock:" + p.getId());
        for (SettlementResult r : results) {
            Order o = orderService.get(r.getOrderId());
            if (o != null) {
                redisTemplate.delete("order:timeout:" + o.getOrderCode());
            }
        }
    }

    // ========== 2. 叠加优惠金额拆分准确性 ==========

    @Test
    public void testStackedPromotionSplitAccuracy() {
        Category cat = createCategory("叠加拆分分类");
        Product p1 = createProduct(cat, "拆分精度A", 133.33f, 100);
        Product p2 = createProduct(cat, "拆分精度B", 266.67f, 100);
        Product p3 = createProduct(cat, "拆分精度C", 99.99f, 100);
        User user = createUser("splitUser");

        // 限时折扣 85折 (只对 p1)
        Promotion timeLimited = createPromotion("限时85折", Promotion.TIME_LIMITED,
                null, null, 0.85f, pastDate(), futureDate());
        PromotionProduct pp = new PromotionProduct();
        pp.setPromotion(timeLimited);
        pp.setProduct(p1);
        promotionProductDAO.save(pp);

        // 满300减50
        createPromotion("满300减50", Promotion.FULL_REDUCTION,
                300f, 50f, null, pastDate(), futureDate());

        // 会员折扣 95折
        createPromotion("会员95折", Promotion.MEMBER_DISCOUNT,
                null, null, 0.95f, pastDate(), futureDate());

        // 单品券: p2 满200减30
        Coupon productCoupon = createCoupon("p2单品券", Coupon.PRODUCT_COUPON, null, p2,
                200f, 30f, null);
        UserCoupon uc = new UserCoupon();
        uc.setUser(user);
        uc.setCoupon(productCoupon);
        uc.setStatus(UserCoupon.UNUSED);
        uc.setCreateDate(new Date());
        userCouponDAO.save(uc);

        // 分类券: 满100减15
        Coupon catCoupon = createCoupon("分类券", Coupon.CATEGORY_COUPON, cat, null,
                100f, 15f, null);
        UserCoupon uc2 = new UserCoupon();
        uc2.setUser(user);
        uc2.setCoupon(catCoupon);
        uc2.setStatus(UserCoupon.UNUSED);
        uc2.setCreateDate(new Date());
        userCouponDAO.save(uc2);

        OrderItem oi1 = createOrderItem(user, p1, 1); // 133.33
        OrderItem oi2 = createOrderItem(user, p2, 1); // 266.67
        OrderItem oi3 = createOrderItem(user, p3, 1); //  99.99

        List<OrderItem> items = Arrays.asList(oi1, oi2, oi3);
        List<UserCoupon> coupons = Arrays.asList(uc, uc2);

        PromotionContext ctx = promotionService.calculatePromotions(items, user, coupons);

        // 1) 每个订单项的优惠明细金额总和 = getTotalDiscountForItem
        for (OrderItem oi : items) {
            float itemTotal = 0f;
            for (OrderItemDiscount d : ctx.getDiscountsForItem(oi.getId())) {
                assertTrue("折扣金额应 > 0", d.getDiscountAmount() > 0);
                itemTotal += d.getDiscountAmount();
            }
            assertEquals("明细之和应与 getTotalDiscountForItem 一致",
                    ctx.getTotalDiscountForItem(oi.getId()), itemTotal, 0.02f);
        }

        // 2) 所有订单项的折扣总和 = getTotalDiscount
        float sumItemDiscounts = 0f;
        for (OrderItem oi : items) {
            sumItemDiscounts += ctx.getTotalDiscountForItem(oi.getId());
        }
        assertEquals("各项折扣之和应等于总折扣",
                ctx.getTotalDiscount(), sumItemDiscounts, 0.02f);

        // 3) 每个订单项的 remaining >= 0.01 (floor protection)
        float totalOriginal = 0f;
        for (OrderItem oi : items) {
            float original = oi.getProduct().getPromotePrice() * oi.getNumber();
            totalOriginal += original;
            float remaining = original - ctx.getTotalDiscountForItem(oi.getId());
            assertTrue("每个订单项实付应 >= 0.01, 实际 = " + remaining, remaining >= 0.01f);
        }

        // 4) 总折扣应合理 (不超过原价)
        assertTrue("总折扣不超过原价", ctx.getTotalDiscount() < totalOriginal);
        assertTrue("应有可观折扣", ctx.getTotalDiscount() > 0);
    }

    // ========== 3. 支付成功 vs 超时释放 竞争 ==========

    @Test
    public void testPaymentVsTimeoutRace() throws Exception {
        Category cat = createCategory("竞争分类");
        Product p = createProduct(cat, "竞争商品", 100f, 50);
        User user = createUser("raceUser");

        inventoryService.ensureStockInRedis(p.getId());

        OrderItem oi = createOrderItem(user, p, 3);
        Order order = new Order();
        order.setOrderCode("RACE_" + System.nanoTime());
        order.setCreateDate(new Date(System.currentTimeMillis() - 31 * 60 * 1000)); // 设为超时
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        SettlementResult result = orderService.createOrderWithSettlement(
                order, Collections.singletonList(oi), null);

        int orderId = result.getOrderId();
        String orderCode = order.getOrderCode();

        // 并发: 一个线程支付, 一个线程取消
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch startGate = new CountDownLatch(1);
        Future<Boolean> payFuture = executor.submit(() -> {
            startGate.await();
            try {
                return orderService.processPayment(orderId);
            } catch (Exception e) {
                return false;
            }
        });
        Future<Boolean> cancelFuture = executor.submit(() -> {
            startGate.await();
            try {
                orderService.cancelOrder(orderId);
                return true; // 取消成功
            } catch (Exception e) {
                return false; // 取消被拒绝
            }
        });

        startGate.countDown(); // 同时放行
        boolean payResult = payFuture.get(10, TimeUnit.SECONDS);
        boolean cancelResult = cancelFuture.get(10, TimeUnit.SECONDS);
        executor.shutdown();

        // 互斥: 只有一个操作应该成功
        assertTrue("支付和取消应互斥, 只有一个成功",
                payResult != cancelResult || (!payResult && !cancelResult));

        // 验证最终状态一致性
        Order finalOrder = orderDAO.findOne(orderId);
        if (payResult) {
            // 支付成功: 状态应为 waitDelivery, 库存已确认扣减
            assertEquals(OrderService.waitDelivery, finalOrder.getStatus());
            Product updated = productDAO.findOne(p.getId());
            assertEquals(47, updated.getStock());
        } else if (cancelResult) {
            // 取消成功: 状态应为 cancelled, 库存已释放
            assertEquals(OrderService.cancelled, finalOrder.getStatus());
            Object available = redisTemplate.opsForValue().get("stock:available:" + p.getId());
            assertEquals(50L, ((Number) available).longValue());
        }

        // 清理
        redisTemplate.delete("stock:available:" + p.getId());
        redisTemplate.delete("stock:lock:" + p.getId());
        redisTemplate.delete("order:timeout:" + orderCode);
        redisTemplate.delete("order:idempotent:" + orderCode);
        redisTemplate.delete("order:lock:" + orderCode);
    }

    // ========== 4. 取消后重复支付回调 ==========

    @Test
    public void testDuplicatePaymentAfterCancel() {
        Category cat = createCategory("取消后回调分类");
        Product p = createProduct(cat, "取消后回调商品", 100f, 50);
        User user = createUser("cancelPayUser");

        inventoryService.ensureStockInRedis(p.getId());

        OrderItem oi = createOrderItem(user, p, 2);
        Order order = new Order();
        order.setOrderCode("CANCEL_PAY_" + System.nanoTime());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        SettlementResult result = orderService.createOrderWithSettlement(
                order, Collections.singletonList(oi), null);
        int orderId = result.getOrderId();
        String orderCode = order.getOrderCode();

        // 先取消
        orderService.cancelOrder(orderId);

        // 验证取消成功
        Order cancelledOrder = orderDAO.findOne(orderId);
        assertEquals(OrderService.cancelled, cancelledOrder.getStatus());

        // 取消后重复支付回调: 应返回 false (不处理)
        boolean payResult = orderService.processPayment(orderId);
        assertFalse("取消后的订单不应被支付处理", payResult);

        // 库存应完全恢复
        Object available = redisTemplate.opsForValue().get("stock:available:" + p.getId());
        assertEquals(50L, ((Number) available).longValue());

        // DB 库存不应被扣减
        Product unchanged = productDAO.findOne(p.getId());
        assertEquals(50, unchanged.getStock());

        // 清理
        redisTemplate.delete("stock:available:" + p.getId());
        redisTemplate.delete("stock:lock:" + p.getId());
        redisTemplate.delete("order:timeout:" + orderCode);
        redisTemplate.delete("order:lock:" + orderCode);
    }

    // ========== 5. 支付成功后取消被拒绝 ==========

    @Test
    public void testCancelAfterPaymentRejected() {
        Category cat = createCategory("支付后取消分类");
        Product p = createProduct(cat, "支付后取消商品", 100f, 50);
        User user = createUser("payCancelUser");

        inventoryService.ensureStockInRedis(p.getId());

        OrderItem oi = createOrderItem(user, p, 2);
        Order order = new Order();
        order.setOrderCode("PAY_CANCEL_" + System.nanoTime());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        SettlementResult result = orderService.createOrderWithSettlement(
                order, Collections.singletonList(oi), null);
        int orderId = result.getOrderId();
        String orderCode = order.getOrderCode();

        // 先支付
        boolean paid = orderService.processPayment(orderId);
        assertTrue("首次支付应成功", paid);

        // 支付后尝试取消: 应抛异常
        try {
            orderService.cancelOrder(orderId);
            fail("支付后取消应抛出异常");
        } catch (RuntimeException e) {
            assertTrue(e.getMessage().contains("只能取消待支付订单")
                    || e.getMessage().contains("订单已支付"));
        }

        // 订单状态仍为 waitDelivery
        Order finalOrder = orderDAO.findOne(orderId);
        assertEquals(OrderService.waitDelivery, finalOrder.getStatus());

        // DB 库存已正确扣减
        Product updated = productDAO.findOne(p.getId());
        assertEquals(48, updated.getStock());

        // 清理
        redisTemplate.delete("stock:available:" + p.getId());
        redisTemplate.delete("stock:lock:" + p.getId());
        redisTemplate.delete("order:idempotent:" + orderCode);
        redisTemplate.delete("order:lock:" + orderCode);
    }

    // ========== 6. 超时任务不取消已支付订单 ==========

    @Test
    public void testTimeoutDoesNotCancelPaidOrder() {
        Category cat = createCategory("超时不取消分类");
        Product p = createProduct(cat, "超时不取消商品", 100f, 50);
        User user = createUser("timeoutSafeUser");

        inventoryService.ensureStockInRedis(p.getId());

        OrderItem oi = createOrderItem(user, p, 2);
        Order order = new Order();
        order.setOrderCode("TIMEOUT_SAFE_" + System.nanoTime());
        order.setCreateDate(new Date(System.currentTimeMillis() - 31 * 60 * 1000)); // 已超时
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        SettlementResult result = orderService.createOrderWithSettlement(
                order, Collections.singletonList(oi), null);
        int orderId = result.getOrderId();
        String orderCode = order.getOrderCode();

        // 先支付成功
        boolean paid = orderService.processPayment(orderId);
        assertTrue(paid);

        // 触发超时扫描 — cancelOrder 应被拒绝但不应抛出未捕获异常
        try {
            orderService.cancelOrder(orderId);
            // 如果静默返回也可以(已支付状态), 但应不改变状态
        } catch (RuntimeException e) {
            // 预期: 拒绝取消
        }

        // 订单状态仍为 waitDelivery
        Order finalOrder = orderDAO.findOne(orderId);
        assertEquals(OrderService.waitDelivery, finalOrder.getStatus());

        // 库存已正确扣减, 未被超时释放
        Product updated = productDAO.findOne(p.getId());
        assertEquals(48, updated.getStock());

        // 清理
        redisTemplate.delete("stock:available:" + p.getId());
        redisTemplate.delete("stock:lock:" + p.getId());
        redisTemplate.delete("order:idempotent:" + orderCode);
        redisTemplate.delete("order:lock:" + orderCode);
    }

    // ========== 7. 重复支付回调幂等性 ==========

    @Test
    public void testRepeatedPaymentCallbackIdempotent() {
        Category cat = createCategory("重复回调分类");
        Product p = createProduct(cat, "重复回调商品", 100f, 50);
        User user = createUser("idempotentUser");

        inventoryService.ensureStockInRedis(p.getId());

        OrderItem oi = createOrderItem(user, p, 3);
        Order order = new Order();
        order.setOrderCode("IDEMP_" + System.nanoTime());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        SettlementResult result = orderService.createOrderWithSettlement(
                order, Collections.singletonList(oi), null);
        int orderId = result.getOrderId();
        String orderCode = order.getOrderCode();

        // 第 1 次回调: 成功
        assertTrue(orderService.processPayment(orderId));
        // 第 2 次回调: 幂等拒绝
        assertFalse(orderService.processPayment(orderId));
        // 第 3 次回调: 仍然拒绝
        assertFalse(orderService.processPayment(orderId));

        // 库存只扣减了一次
        Product updated = productDAO.findOne(p.getId());
        assertEquals(47, updated.getStock());

        // 清理
        redisTemplate.delete("stock:available:" + p.getId());
        redisTemplate.delete("stock:lock:" + p.getId());
        redisTemplate.delete("order:idempotent:" + orderCode);
        redisTemplate.delete("order:lock:" + orderCode);
    }

    // ========== 8. 取消订单幂等性 ==========

    @Test
    public void testCancelOrderIdempotent() {
        Category cat = createCategory("幂等取消分类");
        Product p = createProduct(cat, "幂等取消商品", 100f, 50);
        User user = createUser("cancelIdempUser");

        inventoryService.ensureStockInRedis(p.getId());

        OrderItem oi = createOrderItem(user, p, 3);
        Order order = new Order();
        order.setOrderCode("CANCEL_IDEMP_" + System.nanoTime());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        SettlementResult result = orderService.createOrderWithSettlement(
                order, Collections.singletonList(oi), null);
        int orderId = result.getOrderId();
        String orderCode = order.getOrderCode();

        // 第 1 次取消: 成功
        orderService.cancelOrder(orderId);

        Object available1 = redisTemplate.opsForValue().get("stock:available:" + p.getId());
        assertEquals(50L, ((Number) available1).longValue());

        // 第 2 次取消: 幂等, 不应报错也不应重复释放库存
        orderService.cancelOrder(orderId);

        // 库存仍为 50 (没有被重复释放变成 53)
        Object available2 = redisTemplate.opsForValue().get("stock:available:" + p.getId());
        assertEquals(50L, ((Number) available2).longValue());

        // 状态仍为 cancelled
        Order finalOrder = orderDAO.findOne(orderId);
        assertEquals(OrderService.cancelled, finalOrder.getStatus());

        // 清理
        redisTemplate.delete("stock:available:" + p.getId());
        redisTemplate.delete("stock:lock:" + p.getId());
        redisTemplate.delete("order:lock:" + orderCode);
    }

    // ========== 9. 并发支付回调 (多线程同时调用 processPayment) ==========

    @Test
    public void testConcurrentPaymentCallbacks() throws Exception {
        Category cat = createCategory("并发回调分类");
        Product p = createProduct(cat, "并发回调商品", 100f, 50);
        User user = createUser("concPayUser");

        inventoryService.ensureStockInRedis(p.getId());

        OrderItem oi = createOrderItem(user, p, 3);
        Order order = new Order();
        order.setOrderCode("CONC_PAY_" + System.nanoTime());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        SettlementResult result = orderService.createOrderWithSettlement(
                order, Collections.singletonList(oi), null);
        int orderId = result.getOrderId();
        String orderCode = order.getOrderCode();

        // 10 个线程同时调用 processPayment
        int threads = 10;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch endLatch = new CountDownLatch(threads);
        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger failCount = new AtomicInteger(0);

        for (int i = 0; i < threads; i++) {
            executor.submit(() -> {
                try {
                    startGate.await();
                    boolean r = orderService.processPayment(orderId);
                    if (r) successCount.incrementAndGet();
                    else failCount.incrementAndGet();
                } catch (Exception e) {
                    failCount.incrementAndGet();
                } finally {
                    endLatch.countDown();
                }
            });
        }

        startGate.countDown();
        endLatch.await(30, TimeUnit.SECONDS);
        executor.shutdown();

        // 恰好 1 个成功
        assertEquals("应恰好有 1 个支付成功", 1, successCount.get());

        // 库存只扣减了一次
        Product updated = productDAO.findOne(p.getId());
        assertEquals(47, updated.getStock());

        // 清理
        redisTemplate.delete("stock:available:" + p.getId());
        redisTemplate.delete("stock:lock:" + p.getId());
        redisTemplate.delete("order:idempotent:" + orderCode);
        redisTemplate.delete("order:lock:" + orderCode);
    }

    // ========== 10. 叠加优惠 + 优惠券的完整下单 → 取消 → 优惠券释放 ==========

    @Test
    public void testFullPromotionOrderThenCancelReleasesCoupons() {
        Category cat = createCategory("完整流程分类");
        Product p = createProduct(cat, "完整流程商品", 200f, 50);
        User user = createUser("fullFlowUser");

        inventoryService.ensureStockInRedis(p.getId());

        // 创建优惠券
        Coupon coupon = createCoupon("单品减20", Coupon.PRODUCT_COUPON, null, p,
                100f, 20f, 10);
        redisTemplate.opsForValue().set("coupon:remain:" + coupon.getId(), 10);

        // 用户领取优惠券
        couponService.claimCoupon(user, coupon.getId());
        List<UserCoupon> available = couponService.getAvailableCoupons(user);
        assertEquals(1, available.size());

        // 满200减30
        createPromotion("满200减30", Promotion.FULL_REDUCTION,
                200f, 30f, null, pastDate(), futureDate());

        OrderItem oi = createOrderItem(user, p, 2); // 400

        Order order = new Order();
        order.setOrderCode("FULL_" + System.nanoTime());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        SettlementResult result = orderService.createOrderWithSettlement(
                order, Collections.singletonList(oi), available);

        // 验证优惠券已锁定
        UserCoupon locked = userCouponDAO.findOne(available.get(0).getId());
        assertEquals(UserCoupon.LOCKED, locked.getStatus());

        // 取消订单
        orderService.cancelOrder(result.getOrderId());

        // 验证优惠券已释放
        UserCoupon released = userCouponDAO.findOne(available.get(0).getId());
        assertEquals(UserCoupon.UNUSED, released.getStatus());
        assertNull(released.getOrderCode());

        // 验证 Redis 优惠券计数恢复
        Object remain = redisTemplate.opsForValue().get("coupon:remain:" + coupon.getId());
        assertEquals(10L, ((Number) remain).longValue());

        // 验证库存恢复
        Object availableStock = redisTemplate.opsForValue().get("stock:available:" + p.getId());
        assertEquals(50L, ((Number) availableStock).longValue());

        // 清理
        redisTemplate.delete("stock:available:" + p.getId());
        redisTemplate.delete("stock:lock:" + p.getId());
        redisTemplate.delete("coupon:remain:" + coupon.getId());
        redisTemplate.delete("order:lock:" + order.getOrderCode());
    }
}
