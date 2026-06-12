package com.ozm.tmall;

import com.ozm.tmall.entity.pojo.*;
import com.ozm.tmall.entity.service.FulfillmentStatus;
import com.ozm.tmall.entity.service.OrderService;
import com.ozm.tmall.entity.service.PriceProtectionService;
import com.ozm.tmall.entity.service.SettlementResult;
import com.ozm.tmall.es.ProductESDAO;
import org.junit.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * 分阶段履约与优惠保价综合测试:
 * - 购物车合并下单 + 组合促销拆分
 * - 分批发货
 * - 部分退款 + 库存/优惠券回补
 * - 保价差额计算
 * - 过期优惠券按快照回补
 * - 库存预占拆分释放
 * - 并发部分退款
 * - 缓存一致性
 */
public class FulfillmentPriceProtectionTest extends BaseTest {

    @Autowired
    private ProductESDAO productESDAO;

    // ===== 辅助方法 =====

    private Order createPaidOrder(User user, List<OrderItem> items, String codePrefix) {
        for (OrderItem oi : items) {
            inventoryService.ensureStockInRedis(oi.getProduct().getId());
        }

        Order order = new Order();
        order.setOrderCode(codePrefix + "_" + System.currentTimeMillis());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        orderService.createOrderWithSettlement(order, items, null);

        // 支付
        orderService.processPayment(order.getId());
        return order;
    }

    private void cleanupRedis(Product... products) {
        for (Product p : products) {
            redisTemplate.delete("stock:available:" + p.getId());
            redisTemplate.delete("stock:lock:" + p.getId());
        }
    }

    private void cleanupRedisFull(Order order, Product... products) {
        cleanupRedis(products);
        if (order != null) {
            redisTemplate.delete("order:timeout:" + order.getOrderCode());
            redisTemplate.delete("order:idempotent:" + order.getOrderCode());
        }
    }

    // ===== 测试 1: 购物车合并下单 + 组合促销拆分 + 履约信息 =====

    @Test
    public void testCartMergedOrderWithFulfillment() {
        Category cat = createCategory("履约合并分类");
        Product p1 = createProduct(cat, "履约商品A", 100f, 50);
        Product p2 = createProduct(cat, "履约商品B", 200f, 50);
        User user = createUser("fulfillUser1");

        inventoryService.ensureStockInRedis(p1.getId());
        inventoryService.ensureStockInRedis(p2.getId());

        // 满减: 满200减30
        createPromotion("履约满减", Promotion.FULL_REDUCTION,
                200f, 30f, null, pastDate(), futureDate());

        OrderItem oi1 = createOrderItem(user, p1, 2); // 200
        OrderItem oi2 = createOrderItem(user, p2, 1); // 200

        Order order = new Order();
        order.setOrderCode("FULFILL_MERGE_" + System.currentTimeMillis());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        List<OrderItem> items = Arrays.asList(oi1, oi2);
        SettlementResult result = orderService.createOrderWithSettlement(order, items, null);

        // 验证原价
        assertEquals("原价应正确", 400f, result.getTotalOriginal(), 0.01f);
        assertTrue("应有满减折扣", result.getTotalDiscount() >= 29f);

        // 验证各订单项有价格快照
        for (OrderItem oi : items) {
            OrderItem reloaded = orderItemService.get(oi.getId());
            assertTrue("应有快照单价", reloaded.getSnapshotUnitPrice() > 0);
            assertEquals("履约状态应为 PENDING", FulfillmentStatus.PENDING, reloaded.getFulfillmentStatus());
            assertEquals("已发货数量应为 0", 0, reloaded.getShippedQuantity());
        }

        cleanupRedisFull(order, p1, p2);
    }

    // ===== 测试 2: 分批发货 =====

    @Test
    public void testBatchShipping() {
        Category cat = createCategory("分批发货分类");
        Product p1 = createProduct(cat, "分批商品A", 100f, 50);
        Product p2 = createProduct(cat, "分批商品B", 150f, 50);
        User user = createUser("batchShipUser");

        OrderItem oi1 = createOrderItem(user, p1, 5);
        OrderItem oi2 = createOrderItem(user, p2, 3);
        List<OrderItem> items = Arrays.asList(oi1, oi2);

        Order order = createPaidOrder(user, items, "BATCH_SHIP");
        int orderId = order.getId();

        // 第一批: 商品A发2件, 商品B发1件
        Map<Integer, Integer> shipment1 = new LinkedHashMap<>();
        shipment1.put(oi1.getId(), 2);
        shipment1.put(oi2.getId(), 1);
        fulfillmentService.batchShip(orderId, shipment1);

        // 验证部分发货状态
        OrderItem r1 = orderItemService.get(oi1.getId());
        assertEquals(FulfillmentStatus.PARTIALLY_SHIPPED, r1.getFulfillmentStatus());
        assertEquals(2, r1.getShippedQuantity());

        OrderItem r2 = orderItemService.get(oi2.getId());
        assertEquals(FulfillmentStatus.PARTIALLY_SHIPPED, r2.getFulfillmentStatus());
        assertEquals(1, r2.getShippedQuantity());

        // 订单仍为 waitDelivery (未全部发货)
        Order afterShip1 = orderService.get(orderId);
        assertEquals(OrderService.waitDelivery, afterShip1.getStatus());

        // 第二批: 商品A发剩余3件, 商品B发剩余2件
        Map<Integer, Integer> shipment2 = new LinkedHashMap<>();
        shipment2.put(oi1.getId(), 3);
        shipment2.put(oi2.getId(), 2);
        fulfillmentService.batchShip(orderId, shipment2);

        // 验证全部发货
        OrderItem r1b = orderItemService.get(oi1.getId());
        assertEquals(FulfillmentStatus.SHIPPED, r1b.getFulfillmentStatus());
        assertEquals(5, r1b.getShippedQuantity());

        // 订单应变为 waitConfirm
        Order afterShip2 = orderService.get(orderId);
        assertEquals(OrderService.waitConfirm, afterShip2.getStatus());
        assertNotNull("应有发货时间", afterShip2.getDeliveryDate());

        cleanupRedisFull(afterShip2, p1, p2);
    }

    // ===== 测试 3: 部分退款 + 库存释放 + 优惠券回补 =====

    @Test
    public void testPartialRefundWithStockAndCouponRollback() {
        Category cat = createCategory("部分退款分类");
        Product p = createProduct(cat, "退款商品", 100f, 50);
        User user = createUser("refundUser");

        // 创建单品优惠券
        Coupon coupon = createCoupon("退款单品券", Coupon.PRODUCT_COUPON, null, p,
                null, 10f, 5);
        couponService.claimCoupon(user, coupon.getId());
        List<UserCoupon> coupons = couponService.getAvailableCoupons(user);

        OrderItem oi = createOrderItem(user, p, 3);
        List<OrderItem> items = Collections.singletonList(oi);

        Order order = createPaidOrder(user, items, "REFUND");
        int orderId = order.getId();

        // 验证支付后库存已确认
        Product afterPay = productDAO.findOne(p.getId());
        assertEquals("支付后库存应减少3", 47, afterPay.getStock());

        // 部分退款: 退1件
        Map<Integer, Integer> refundItems = new LinkedHashMap<>();
        refundItems.put(oi.getId(), 1);
        List<OrderItemRefund> refunds = fulfillmentService.partialRefund(orderId, refundItems, "质量原因");

        assertEquals("应有1条退款记录", 1, refunds.size());
        OrderItemRefund refund = refunds.get(0);
        assertTrue("退款金额应 > 0", refund.getRefundAmount() > 0);
        assertEquals("退款数量应为1", 1, refund.getRefundQuantity());

        // 验证库存回补 (已确认的库存被释放回 available)
        Product afterRefund = productDAO.findOne(p.getId());
        assertEquals("退款后库存应回补1件", 48, afterRefund.getStock());

        // 验证订单累计退款
        Order afterRefundOrder = orderService.get(orderId);
        assertTrue("应有累计退款", afterRefundOrder.getTotalRefunded() > 0);

        cleanupRedisFull(afterRefundOrder, p);
    }

    // ===== 测试 4: 保价差额计算 =====

    @Test
    public void testPriceProtectionCalculation() {
        Category cat = createCategory("保价分类");
        Product p = createProduct(cat, "保价商品", 200f, 50);
        User user = createUser("priceProtUser");

        OrderItem oi = createOrderItem(user, p, 2);
        List<OrderItem> items = Collections.singletonList(oi);

        Order order = createPaidOrder(user, items, "PRICE_PROT");
        int orderId = order.getId();

        // 验证快照已创建
        OrderItem reloaded = orderItemService.get(oi.getId());
        assertEquals("快照价格应为下单时价格", 200f, reloaded.getSnapshotUnitPrice(), 0.01f);

        // 验证保价窗口已设置
        Order paidOrder = orderService.get(orderId);
        assertNotNull("应有保价截止时间", paidOrder.getPriceProtectionExpireDate());

        // 降价: 修改商品价格
        p.setPromotePrice(150f);
        productDAO.save(p);

        // 计算保价差额
        float diff = priceProtectionService.calculateProtectionDifference(oi.getId());
        // 差额 = (200 - 150) * 2 = 100
        assertEquals("保价差额应正确", 100f, diff, 0.01f);

        // 申请保价
        PriceProtectionClaim claim = priceProtectionService.submitClaim(orderId, oi.getId(), user);
        assertNotNull(claim);
        assertEquals("快照价应为200", 200f, claim.getSnapshotPrice(), 0.01f);
        assertEquals("当前价应为150", 150f, claim.getCurrentPrice(), 0.01f);
        assertEquals("差额应为50", 50f, claim.getPriceDifference(), 0.01f);
        assertEquals("总保价金额应为100", 100f, claim.getTotalClaim(), 0.01f);
        assertEquals("状态应为 PENDING", PriceProtectionClaim.PENDING, claim.getStatus());

        // 审批通过
        boolean approved = priceProtectionService.approveClaim(claim.getId(), "同意保价");
        assertTrue("审批应成功", approved);

        // 验证退款已计入订单
        Order finalOrder = orderService.get(orderId);
        assertEquals("累计退款应含保价差额", 100f, finalOrder.getTotalRefunded(), 0.01f);

        cleanupRedisFull(finalOrder, p);
    }

    // ===== 测试 5: 保价审批拒绝 =====

    @Test
    public void testPriceProtectionRejection() {
        Category cat = createCategory("保价拒绝分类");
        Product p = createProduct(cat, "保价拒绝商品", 200f, 50);
        User user = createUser("rejectUser");

        OrderItem oi = createOrderItem(user, p, 1);
        Order order = createPaidOrder(user, Collections.singletonList(oi), "REJECT");

        // 降价
        p.setPromotePrice(150f);
        productDAO.save(p);

        // 申请保价
        PriceProtectionClaim claim = priceProtectionService.submitClaim(order.getId(), oi.getId(), user);

        // 审批拒绝
        priceProtectionService.rejectClaim(claim.getId(), "不符合保价条件");

        // 验证状态
        PriceProtectionClaim rejected = priceProtectionClaimDAO.findOne(claim.getId());
        assertEquals(PriceProtectionClaim.REJECTED, rejected.getStatus());
        assertNotNull("应有拒绝原因", rejected.getReason());

        // 验证订单退款为0
        Order finalOrder = orderService.get(order.getId());
        assertEquals("拒绝后退款应为0", 0f, finalOrder.getTotalRefunded(), 0.01f);

        cleanupRedisFull(finalOrder, p);
    }

    // ===== 测试 6: 保价窗口过期 =====

    @Test(expected = RuntimeException.class)
    public void testPriceProtectionExpired() {
        Category cat = createCategory("保价过期分类");
        Product p = createProduct(cat, "保价过期商品", 200f, 50);
        User user = createUser("expiredUser");

        OrderItem oi = createOrderItem(user, p, 1);
        Order order = createPaidOrder(user, Collections.singletonList(oi), "EXPIRED");

        // 手动设置保价窗口已过期
        order.setPriceProtectionExpireDate(new Date(System.currentTimeMillis() - 1000));
        orderService.update(order);

        // 降价
        p.setPromotePrice(100f);
        productDAO.save(p);

        // 申请保价应抛异常
        priceProtectionService.submitClaim(order.getId(), oi.getId(), user);
    }

    // ===== 测试 7: 过期优惠券按快照回补 =====

    @Test
    public void testExpiredCouponSnapshotRestore() {
        Category cat = createCategory("过期券分类");
        Product p = createProduct(cat, "过期券商品", 100f, 50);
        User user = createUser("expiredCouponUser");

        // 创建优惠券并领取
        Coupon coupon = createCoupon("即将过期券", Coupon.PRODUCT_COUPON, null, p,
                null, 15f, 3);
        couponService.claimCoupon(user, coupon.getId());

        List<UserCoupon> coupons = couponService.getAvailableCoupons(user);
        assertNotNull(coupons);

        OrderItem oi = createOrderItem(user, p, 2);
        Order order = new Order();
        order.setOrderCode("EXPIRED_COUPON_" + System.currentTimeMillis());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        orderService.createOrderWithSettlement(order, Collections.singletonList(oi), coupons);
        orderService.processPayment(order.getId());

        // 模拟优惠券过期
        coupon.setEndTime(new Date(System.currentTimeMillis() - 1000));
        couponDAO.save(coupon);

        // 部分退款: 退1件
        Map<Integer, Integer> refundItems = new LinkedHashMap<>();
        refundItems.put(oi.getId(), 1);
        List<OrderItemRefund> refunds = fulfillmentService.partialRefund(order.getId(), refundItems, "部分退");

        assertEquals("应有1条退款记录", 1, refunds.size());

        // 验证优惠券回补: 即使券已过期, 也应创建了新的 UNUSED 记录
        List<UserCoupon> userCoupons = userCouponDAO.findByUserAndStatus(user, UserCoupon.UNUSED);
        assertTrue("应有回补的优惠券", userCoupons.size() >= 1);

        cleanupRedisFull(order, p);
    }

    // ===== 测试 8: 库存预占拆分释放 =====

    @Test
    public void testSplitStockRelease() {
        Category cat = createCategory("拆分释放分类");
        Product p = createProduct(cat, "拆分释放商品", 100f, 20);
        User user = createUser("splitReleaseUser");

        inventoryService.ensureStockInRedis(p.getId());

        OrderItem oi = createOrderItem(user, p, 5);
        Order order = new Order();
        order.setOrderCode("SPLIT_REL_" + System.currentTimeMillis());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        orderService.createOrderWithSettlement(order, Collections.singletonList(oi), null);

        // 验证预占: available = 15, lock = 5
        Object available = redisTemplate.opsForValue().get("stock:available:" + p.getId());
        assertEquals(15L, ((Number) available).longValue());

        // 部分取消: 取消整个订单项 (waitPay 状态)
        fulfillmentService.partialCancel(order.getId(), Collections.singletonList(oi.getId()));

        // 验证库存释放
        Object availableAfter = redisTemplate.opsForValue().get("stock:available:" + p.getId());
        assertEquals("库存应全部释放", 20L, ((Number) availableAfter).longValue());

        cleanupRedisFull(order, p);
    }

    // ===== 测试 9: 并发部分退款 =====

    @Test
    public void testConcurrentPartialRefund() throws Exception {
        Category cat = createCategory("并发退款分类");
        Product p = createProduct(cat, "并发退款商品", 100f, 50);
        User user = createUser("concRefundUser");

        OrderItem oi = createOrderItem(user, p, 10);
        Order order = createPaidOrder(user, Collections.singletonList(oi), "CONC_REFUND");
        int orderId = order.getId();

        int threadCount = 5;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);

        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger failCount = new AtomicInteger(0);

        for (int i = 0; i < threadCount; i++) {
            executor.submit(() -> {
                try {
                    startLatch.await();
                    Map<Integer, Integer> refundItems = new LinkedHashMap<>();
                    refundItems.put(oi.getId(), 2); // 每次退2件
                    fulfillmentService.partialRefund(orderId, refundItems, "并发退款");
                    successCount.incrementAndGet();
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

        // 总共10件, 每次退2件, 最多5次成功
        assertTrue("应有成功的退款", successCount.get() > 0);
        assertTrue("成功+失败应等于线程数", successCount.get() + failCount.get() == threadCount);

        cleanupRedisFull(order, p);
    }

    // ===== 测试 10: ES 价格同步一致性 =====

    @Test
    public void testESPriceSyncAfterFulfillment() {
        Category cat = createCategory("ES履约同步分类");
        Product p = createProduct(cat, "ES履约商品", 200f, 50);
        User user = createUser("esFulfillUser");

        // 初始同步
        productService.syncPricesToES();

        OrderItem oi = createOrderItem(user, p, 2);
        Order order = createPaidOrder(user, Collections.singletonList(oi), "ES_FULFILL");

        // 修改价格
        p.setPromotePrice(150f);
        productService.update(p);

        // 验证 ES 已更新
        Product esProduct = productESDAO.findOne(p.getId());
        assertNotNull("ES应有此商品", esProduct);
        assertEquals("ES价格应同步", 150f, esProduct.getPromotePrice(), 0.01f);

        cleanupRedisFull(order, p);
    }

    // ===== 测试 11: 保价申请无价差 =====

    @Test(expected = RuntimeException.class)
    public void testPriceProtectionNoDifference() {
        Category cat = createCategory("无价差分类");
        Product p = createProduct(cat, "无价差商品", 100f, 50);
        User user = createUser("noDiffUser");

        OrderItem oi = createOrderItem(user, p, 1);
        Order order = createPaidOrder(user, Collections.singletonList(oi), "NO_DIFF");

        // 不降价, 申请保价应抛异常
        priceProtectionService.submitClaim(order.getId(), oi.getId(), user);
    }

    // ===== 测试 12: 重复支付回调与部分退款互不影响 =====

    @Test
    public void testDuplicatePaymentAndPartialRefund() {
        Category cat = createCategory("重复支付退款分类");
        Product p = createProduct(cat, "重复支付退款商品", 100f, 50);
        User user = createUser("dupPayRefundUser");

        OrderItem oi = createOrderItem(user, p, 3);
        Order order = new Order();
        order.setOrderCode("DUP_PAY_REF_" + System.currentTimeMillis());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        inventoryService.ensureStockInRedis(p.getId());
        orderService.createOrderWithSettlement(order, Collections.singletonList(oi), null);

        // 第一次支付
        boolean first = orderService.processPayment(order.getId());
        assertTrue(first);

        // 重复支付
        boolean second = orderService.processPayment(order.getId());
        assertFalse("重复支付应被拒绝", second);

        // 部分退款 (应正常工作)
        Map<Integer, Integer> refundItems = new LinkedHashMap<>();
        refundItems.put(oi.getId(), 1);
        List<OrderItemRefund> refunds = fulfillmentService.partialRefund(order.getId(), refundItems, "部分退");
        assertEquals(1, refunds.size());

        // 验证订单状态仍为 waitDelivery
        Order finalOrder = orderService.get(order.getId());
        assertEquals(OrderService.waitDelivery, finalOrder.getStatus());

        cleanupRedisFull(finalOrder, p);
    }

    // ===== 测试 13: 组合促销拆分后分批发货 =====

    @Test
    public void testComboPromotionSplitBatchShipping() {
        Category cat = createCategory("组合促销分批分类");
        Product p1 = createProduct(cat, "组合A", 120f, 50);
        Product p2 = createProduct(cat, "组合B", 80f, 50);
        User user = createUser("comboShipUser");

        // 限时折扣: 9折
        Promotion timePromo = createPromotion("限时9折", Promotion.TIME_LIMITED,
                null, null, 0.9f, pastDate(), futureDate());
        PromotionProduct pp1 = new PromotionProduct();
        pp1.setPromotion(timePromo);
        pp1.setProduct(p1);
        promotionProductDAO.save(pp1);
        PromotionProduct pp2 = new PromotionProduct();
        pp2.setPromotion(timePromo);
        pp2.setProduct(p2);
        promotionProductDAO.save(pp2);

        // 满减
        createPromotion("满200减25", Promotion.FULL_REDUCTION,
                200f, 25f, null, pastDate(), futureDate());

        OrderItem oi1 = createOrderItem(user, p1, 2); // 240
        OrderItem oi2 = createOrderItem(user, p2, 1); // 80

        Order order = createPaidOrder(user, Arrays.asList(oi1, oi2), "COMBO_SHIP");

        // 验证各订单项实付之和约等于订单实付
        float sumItemPayment = 0;
        for (OrderItem item : Arrays.asList(oi1, oi2)) {
            OrderItem r = orderItemService.get(item.getId());
            sumItemPayment += r.getActualPayment();
        }
        Order paidOrder = orderService.get(order.getId());
        assertEquals("订单项实付之和应约等于订单实付",
                paidOrder.getActualPayment(), sumItemPayment, 0.5f);

        // 分批发货: 先发商品A
        Map<Integer, Integer> ship1 = new LinkedHashMap<>();
        ship1.put(oi1.getId(), 2);
        fulfillmentService.batchShip(order.getId(), ship1);

        // 商品A应为 SHIPPED, 商品B应为 PENDING
        OrderItem r1 = orderItemService.get(oi1.getId());
        assertEquals(FulfillmentStatus.SHIPPED, r1.getFulfillmentStatus());
        OrderItem r2 = orderItemService.get(oi2.getId());
        assertEquals(FulfillmentStatus.PENDING, r2.getFulfillmentStatus());

        // 订单仍为 waitDelivery
        assertEquals(OrderService.waitDelivery, orderService.get(order.getId()).getStatus());

        // 发商品B
        Map<Integer, Integer> ship2 = new LinkedHashMap<>();
        ship2.put(oi2.getId(), 1);
        fulfillmentService.batchShip(order.getId(), ship2);

        // 订单应变为 waitConfirm
        assertEquals(OrderService.waitConfirm, orderService.get(order.getId()).getStatus());

        cleanupRedisFull(order, p1, p2);
    }
}
