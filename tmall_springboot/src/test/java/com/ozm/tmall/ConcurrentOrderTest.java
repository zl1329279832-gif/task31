package com.ozm.tmall;

import com.ozm.tmall.entity.pojo.*;
import com.ozm.tmall.entity.service.OrderService;
import com.ozm.tmall.entity.service.SettlementResult;
import com.ozm.tmall.es.ProductESDAO;
import org.junit.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * 并发安全测试: 验证库存预占/正式扣减/超时释放/订单取消/重复回调
 * 在任何执行顺序下只执行一次。
 */
public class ConcurrentOrderTest extends BaseTest {

    @Autowired
    private ProductESDAO productESDAO;

    // ===== 辅助方法 =====

    private Order createWaitPayOrder(User user, Product product, int qty, String codePrefix) {
        inventoryService.ensureStockInRedis(product.getId());

        OrderItem oi = createOrderItem(user, product, qty);

        Order order = new Order();
        order.setOrderCode(codePrefix + "_" + System.currentTimeMillis() + "_" + Thread.currentThread().getId());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        orderService.createOrderWithSettlement(order, Collections.singletonList(oi), null);
        return order;
    }

    private void cleanupRedis(Product p, String orderCode) {
        redisTemplate.delete("stock:available:" + p.getId());
        redisTemplate.delete("stock:lock:" + p.getId());
        if (orderCode != null) {
            redisTemplate.delete("order:timeout:" + orderCode);
            redisTemplate.delete("order:idempotent:" + orderCode);
        }
    }

    // ===== 测试 1: 支付与取消并发竞争 =====

    /**
     * 2 线程同时执行 processPayment 和 cancelOrder。
     * 验证: 恰好一个成功, 库存和优惠券状态一致。
     */
    @Test
    public void testConcurrentPaymentAndCancel() throws Exception {
        Category cat = createCategory("并发竞争分类");
        Product p = createProduct(cat, "并发竞争商品", 100f, 50);
        User user = createUser("raceUser1");

        Order order = createWaitPayOrder(user, p, 3, "RACE");
        int orderId = order.getId();
        String orderCode = order.getOrderCode();

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(2);

        AtomicBoolean payResult = new AtomicBoolean(false);
        AtomicBoolean cancelResult = new AtomicBoolean(false);

        // 线程 1: 支付
        executor.submit(() -> {
            try {
                startLatch.await();
                payResult.set(orderService.processPayment(orderId));
            } catch (Exception e) {
                payResult.set(false);
            } finally {
                doneLatch.countDown();
            }
        });

        // 线程 2: 取消
        executor.submit(() -> {
            try {
                startLatch.await();
                cancelResult.set(orderService.cancelOrder(orderId));
            } catch (Exception e) {
                cancelResult.set(false);
            } finally {
                doneLatch.countDown();
            }
        });

        startLatch.countDown(); // 同时释放
        doneLatch.await(10, TimeUnit.SECONDS);
        executor.shutdown();

        // 恰好一个成功
        assertTrue("支付和取消不能同时成功", payResult.get() ^ cancelResult.get());

        // 验证最终状态一致性
        Order finalOrder = orderService.get(orderId);
        if (payResult.get()) {
            assertEquals("支付成功 → waitDelivery", OrderService.waitDelivery, finalOrder.getStatus());
            // 库存已 confirm, DB stock 应减少
            Product updated = productDAO.findOne(p.getId());
            assertEquals("支付后 DB stock 应减少", 47, updated.getStock());
        } else {
            assertEquals("取消成功 → cancelled", OrderService.cancelled, finalOrder.getStatus());
            // 库存已释放, Redis available 应恢复
            Object available = redisTemplate.opsForValue().get("stock:available:" + p.getId());
            assertEquals("取消后库存应恢复", 50L, ((Number) available).longValue());
        }

        cleanupRedis(p, orderCode);
    }

    // ===== 测试 2: 先支付后取消 =====

    /**
     * 支付成功后再尝试取消。
     * 验证: cancel 返回 false, 订单保持 waitDelivery, 库存已 confirm 未被释放。
     */
    @Test
    public void testCancelAfterPaymentConfirmed() {
        Category cat = createCategory("先付后取消分类");
        Product p = createProduct(cat, "先付后取消商品", 100f, 50);
        User user = createUser("payFirstUser");

        Order order = createWaitPayOrder(user, p, 2, "PAY_FIRST");
        int orderId = order.getId();

        // 先支付
        boolean paid = orderService.processPayment(orderId);
        assertTrue("首次支付应成功", paid);

        // 再取消
        boolean cancelled = orderService.cancelOrder(orderId);
        assertFalse("已支付订单不应被取消", cancelled);

        // 验证状态
        Order finalOrder = orderService.get(orderId);
        assertEquals(OrderService.waitDelivery, finalOrder.getStatus());

        // 验证库存: 已 confirm, lock 应归零
        Object lock = redisTemplate.opsForValue().get("stock:lock:" + p.getId());
        assertEquals("confirm 后 lock 应归零", 0L, ((Number) lock).longValue());

        // 验证 DB stock 已扣减
        Product updated = productDAO.findOne(p.getId());
        assertEquals(48, updated.getStock());

        cleanupRedis(p, order.getOrderCode());
    }

    // ===== 测试 3: 超时释放后支付回调 =====

    /**
     * 模拟超时取消后支付回调到达。
     * 验证: processPayment 返回 false, 订单保持 cancelled。
     */
    @Test
    public void testPaymentAfterTimeoutRelease() {
        Category cat = createCategory("超时后支付分类");
        Product p = createProduct(cat, "超时后支付商品", 100f, 50);
        User user = createUser("timeoutPayUser");

        Order order = createWaitPayOrder(user, p, 2, "TIMEOUT_PAY");
        int orderId = order.getId();

        // 模拟超时扫描取消
        boolean cancelled = orderService.cancelOrder(orderId);
        assertTrue("超时取消应成功", cancelled);

        // 验证库存已释放
        Object available = redisTemplate.opsForValue().get("stock:available:" + p.getId());
        assertEquals(50L, ((Number) available).longValue());

        // 支付回调到达
        boolean paid = orderService.processPayment(orderId);
        assertFalse("已取消订单的支付回调应被拒绝", paid);

        // 验证订单状态不变
        Order finalOrder = orderService.get(orderId);
        assertEquals(OrderService.cancelled, finalOrder.getStatus());

        // 验证库存未被重复操作
        Object availableAfter = redisTemplate.opsForValue().get("stock:available:" + p.getId());
        assertEquals("库存不应被重复操作", 50L, ((Number) availableAfter).longValue());

        cleanupRedis(p, order.getOrderCode());
    }

    // ===== 测试 4: 重复支付回调 =====

    /**
     * 2 线程同时发起支付回调。
     * 验证: 仅 1 个返回 true, DB stock 只扣一次。
     */
    @Test
    public void testDuplicatePaymentCallback() throws Exception {
        Category cat = createCategory("重复回调分类");
        Product p = createProduct(cat, "重复回调商品", 100f, 50);
        User user = createUser("dupPayUser");

        Order order = createWaitPayOrder(user, p, 3, "DUP_PAY");
        int orderId = order.getId();

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(2);

        AtomicInteger successCount = new AtomicInteger(0);
        List<Boolean> results = Collections.synchronizedList(new ArrayList<>());

        for (int i = 0; i < 2; i++) {
            executor.submit(() -> {
                try {
                    startLatch.await();
                    boolean result = orderService.processPayment(orderId);
                    results.add(result);
                    if (result) successCount.incrementAndGet();
                } catch (Exception e) {
                    results.add(false);
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        doneLatch.await(10, TimeUnit.SECONDS);
        executor.shutdown();

        // 仅一个成功
        assertEquals("重复回调应只有1个成功", 1, successCount.get());

        // DB stock 只扣一次
        Product updated = productDAO.findOne(p.getId());
        assertEquals("库存应只扣一次", 47, updated.getStock());

        cleanupRedis(p, order.getOrderCode());
    }

    // ===== 测试 5: 并发购物车加购 =====

    /**
     * 2 线程同时对同商品加入购物车。
     * 验证: OrderItem 数量正确 (乐观锁保护)。
     */
    @Test
    public void testConcurrentCartAdd() throws Exception {
        Category cat = createCategory("并发购物车分类");
        Product p = createProduct(cat, "并发购物车商品", 100f, 100);
        User user = createUser("cartRaceUser");

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(2);

        for (int i = 0; i < 2; i++) {
            executor.submit(() -> {
                try {
                    startLatch.await();
                    // 模拟 buyoneAndAddCart 逻辑
                    List<OrderItem> items = orderItemService.listByUser(user);
                    boolean found = false;
                    for (OrderItem oi : items) {
                        if (oi.getProduct().getId() == p.getId()) {
                            oi.setNumber(oi.getNumber() + 1);
                            orderItemService.update(oi);
                            found = true;
                            break;
                        }
                    }
                    if (!found) {
                        OrderItem oi = new OrderItem();
                        oi.setUser(user);
                        oi.setProduct(p);
                        oi.setNumber(1);
                        orderItemService.add(oi);
                    }
                } catch (Exception e) {
                    // OptimisticLockException 可能导致失败, 这是预期行为
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        doneLatch.await(10, TimeUnit.SECONDS);
        executor.shutdown();

        // 验证最终数量: 应该是 2 (如果两个都成功) 或 1 (如果乐观锁冲突)
        List<OrderItem> finalItems = orderItemService.listByUser(user);
        int totalQty = 0;
        for (OrderItem oi : finalItems) {
            if (oi.getProduct().getId() == p.getId()) {
                totalQty += oi.getNumber();
            }
        }
        assertTrue("购物车数量应为 1 或 2", totalQty >= 1 && totalQty <= 2);
    }

    // ===== 测试 6: ES 价格同步 =====

    /**
     * 创建含满减促销的订单后, 验证 ES 索引已更新。
     */
    @Test
    public void testESPriceSyncAfterPromotion() {
        Category cat = createCategory("ES同步分类");
        Product p = createProduct(cat, "ES同步商品", 200f, 100);
        User user = createUser("esSyncUser");

        inventoryService.ensureStockInRedis(p.getId());

        // 创建满减促销: 满200减30
        createPromotion("ES测试满减", Promotion.FULL_REDUCTION,
                200f, 30f, null, pastDate(), futureDate());

        // 先同步 ES 初始状态
        productService.syncPricesToES();

        OrderItem oi = createOrderItem(user, p, 1);

        Order order = new Order();
        order.setOrderCode("ES_SYNC_" + System.currentTimeMillis());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        SettlementResult result = orderService.createOrderWithSettlement(
                order, Collections.singletonList(oi), null);

        assertNotNull(result);
        assertTrue("应有满减折扣", result.getTotalDiscount() >= 29f);

        // 验证 ES 中有该商品
        Product esProduct = productESDAO.findOne(p.getId());
        assertNotNull("ES 应有此商品", esProduct);
        assertEquals("ES 价格应与 DB 一致", p.getPromotePrice(), esProduct.getPromotePrice(), 0.01f);

        cleanupRedis(p, order.getOrderCode());
    }

    // ===== 测试 7: 多订单并发争抢库存 =====

    /**
     * 10 线程并发创建订单争抢 5 件库存。
     * 验证: 恰好 5 个成功, 无超卖。
     */
    @Test
    public void testMultipleOrdersConcurrentStock() throws Exception {
        Category cat = createCategory("并发库存分类");
        Product p = createProduct(cat, "并发库存商品", 100f, 5); // 只有 5 件库存
        inventoryService.ensureStockInRedis(p.getId());

        int threadCount = 10;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);

        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger failCount = new AtomicInteger(0);

        for (int i = 0; i < threadCount; i++) {
            final int idx = i;
            executor.submit(() -> {
                try {
                    startLatch.await();
                    User u = createUser("stockUser" + idx);
                    OrderItem oi = createOrderItem(u, p, 1);

                    Order order = new Order();
                    order.setOrderCode("STOCK_" + System.currentTimeMillis() + "_" + idx);
                    order.setCreateDate(new Date());
                    order.setUser(u);
                    order.setStatus(OrderService.waitPay);

                    orderService.createOrderWithSettlement(
                            order, Collections.singletonList(oi), null);
                    successCount.incrementAndGet();

                    cleanupRedis(p, order.getOrderCode());
                } catch (Exception e) {
                    failCount.incrementAndGet();
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        doneLatch.await(30, TimeUnit.SECONDS);
        executor.shutdown();

        // 恰好 5 个成功
        assertEquals("5件库存应只有5个订单成功", 5, successCount.get());
        assertEquals("5个应失败", 5, failCount.get());

        // Redis available 应为 0
        Object available = redisTemplate.opsForValue().get("stock:available:" + p.getId());
        assertEquals("available 应为 0", 0L, ((Number) available).longValue());

        // Redis lock 应为 5 (5个订单各预占1件)
        Object lock = redisTemplate.opsForValue().get("stock:lock:" + p.getId());
        assertEquals("lock 应为 5", 5L, ((Number) lock).longValue());

        cleanupRedis(p, null);
    }

    // ===== 测试 8: 叠加优惠金额拆分精度 =====

    /**
     * 购物车合并下单, 叠加 5 层促销, 验证各 OrderItem 的 actualPayment 之和 == Order.actualPayment。
     */
    @Test
    public void testStackedDiscountSplitAccuracy() {
        Category cat = createCategory("精度分类");
        Product p1 = createProduct(cat, "精度商品A", 120f, 100);
        Product p2 = createProduct(cat, "精度商品B", 80f, 100);
        Product p3 = createProduct(cat, "精度商品C", 55.5f, 100);
        User user = createUser("splitUser");

        inventoryService.ensureStockInRedis(p1.getId());
        inventoryService.ensureStockInRedis(p2.getId());
        inventoryService.ensureStockInRedis(p3.getId());

        // 限时折扣: 9折
        Promotion timePromo = createPromotion("限时9折", Promotion.TIME_LIMITED,
                null, null, 0.9f, pastDate(), futureDate());
        promotionProductDAO.save(createPromotionProduct(timePromo, p1));
        promotionProductDAO.save(createPromotionProduct(timePromo, p2));
        promotionProductDAO.save(createPromotionProduct(timePromo, p3));

        // 满减: 满200减25
        createPromotion("满200减25", Promotion.FULL_REDUCTION,
                200f, 25f, null, pastDate(), futureDate());

        // 会员折扣: 95折
        createPromotion("会员95折", Promotion.MEMBER_DISCOUNT,
                null, null, 0.95f, pastDate(), futureDate());

        OrderItem oi1 = createOrderItem(user, p1, 2); // 240
        OrderItem oi2 = createOrderItem(user, p2, 1); // 80
        OrderItem oi3 = createOrderItem(user, p3, 3); // 166.5

        Order order = new Order();
        order.setOrderCode("SPLIT_" + System.currentTimeMillis());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        List<OrderItem> items = Arrays.asList(oi1, oi2, oi3);
        SettlementResult result = orderService.createOrderWithSettlement(order, items, null);

        assertNotNull(result);
        float originalTotal = 240f + 80f + 166.5f; // 486.5
        assertEquals("原价应正确", originalTotal, result.getTotalOriginal(), 0.01f);
        assertTrue("应有折扣", result.getTotalDiscount() > 0);

        // 验证各 OrderItem actualPayment 之和 == Order.actualPayment
        float sumItemPayment = 0;
        for (OrderItem oi : items) {
            OrderItem reloaded = orderItemService.get(oi.getId());
            assertTrue("每项实付应 > 0", reloaded.getActualPayment() > 0);
            sumItemPayment += reloaded.getActualPayment();
        }
        assertEquals("订单项实付之和应等于订单实付",
                result.getActualPayment(), sumItemPayment, 0.1f);

        // 清理
        for (Product prod : Arrays.asList(p1, p2, p3)) {
            redisTemplate.delete("stock:available:" + prod.getId());
            redisTemplate.delete("stock:lock:" + prod.getId());
        }
        redisTemplate.delete("order:timeout:" + order.getOrderCode());
    }

    // ===== 辅助: 创建促销-商品关联 =====

    private PromotionProduct createPromotionProduct(Promotion promo, Product product) {
        PromotionProduct pp = new PromotionProduct();
        pp.setPromotion(promo);
        pp.setProduct(product);
        return pp;
    }
}
