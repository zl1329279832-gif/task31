package com.ozm.tmall;

import com.ozm.tmall.entity.pojo.*;
import com.ozm.tmall.entity.service.OrderService;
import com.ozm.tmall.entity.service.PromotionService;
import com.ozm.tmall.entity.service.SettlementResult;
import org.junit.Test;

import java.text.SimpleDateFormat;
import java.util.*;

import static org.junit.Assert.*;

public class OrderServiceTest extends BaseTest {

    @Test
    public void testCreateOrderWithSettlement() {
        Category cat = createCategory("结算分类");
        Product p = createProduct(cat, "结算商品", 100f, 50);
        User user = createUser("orderUser1");

        // 初始化 Redis 库存
        inventoryService.ensureStockInRedis(p.getId());

        OrderItem oi = createOrderItem(user, p, 3);

        Order order = new Order();
        order.setOrderCode("TEST" + System.currentTimeMillis());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        SettlementResult result = orderService.createOrderWithSettlement(
                order, Collections.singletonList(oi), null);

        assertNotNull(result);
        assertTrue(result.getOrderId() > 0);
        assertEquals(300f, result.getTotalOriginal(), 0.01f);

        // 验证库存预占
        Object available = redisTemplate.opsForValue().get("stock:available:" + p.getId());
        assertEquals(47L, ((Number) available).longValue());

        // 清理
        redisTemplate.delete("stock:available:" + p.getId());
        redisTemplate.delete("stock:lock:" + p.getId());
        redisTemplate.delete("order:timeout:" + order.getOrderCode());
    }

    @Test(expected = RuntimeException.class)
    public void testCreateOrderInsufficientStock() {
        Category cat = createCategory("库存不足分类");
        Product p = createProduct(cat, "库存不足商品", 100f, 2);
        User user = createUser("orderUser2");

        inventoryService.ensureStockInRedis(p.getId());

        OrderItem oi = createOrderItem(user, p, 5); // 要5件, 只有2件

        Order order = new Order();
        order.setOrderCode("TEST_FAIL_" + System.currentTimeMillis());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        try {
            orderService.createOrderWithSettlement(
                    order, Collections.singletonList(oi), null);
        } finally {
            redisTemplate.delete("stock:available:" + p.getId());
            redisTemplate.delete("stock:lock:" + p.getId());
        }
    }

    @Test(expected = RuntimeException.class)
    public void testCreateOrderExceedsLimit() {
        Category cat = createCategory("限购分类");
        Product p = createProduct(cat, "限购商品", 100f, 100);
        User user = createUser("orderUser3");

        inventoryService.ensureStockInRedis(p.getId());

        // 设置限购: 每人最多5件
        PurchaseLimit limit = new PurchaseLimit();
        limit.setProduct(p);
        limit.setMaxQuantity(5);
        limit.setEnabled(true);
        purchaseLimitDAO.save(limit);

        OrderItem oi = createOrderItem(user, p, 10); // 要10件, 限购5件

        Order order = new Order();
        order.setOrderCode("TEST_LIMIT_" + System.currentTimeMillis());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        try {
            orderService.createOrderWithSettlement(
                    order, Collections.singletonList(oi), null);
        } finally {
            redisTemplate.delete("stock:available:" + p.getId());
            redisTemplate.delete("stock:lock:" + p.getId());
        }
    }

    @Test
    public void testCancelOrderRollback() {
        Category cat = createCategory("取消分类");
        Product p = createProduct(cat, "取消商品", 100f, 50);
        User user = createUser("orderUser4");

        inventoryService.ensureStockInRedis(p.getId());

        OrderItem oi = createOrderItem(user, p, 3);

        Order order = new Order();
        order.setOrderCode("CANCEL_" + System.currentTimeMillis());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        SettlementResult result = orderService.createOrderWithSettlement(
                order, Collections.singletonList(oi), null);

        // 验证库存已预占
        Object availableBefore = redisTemplate.opsForValue().get("stock:available:" + p.getId());
        assertEquals(47L, ((Number) availableBefore).longValue());

        // 取消订单
        orderService.cancelOrder(result.getOrderId());

        // 验证库存已释放
        Object availableAfter = redisTemplate.opsForValue().get("stock:available:" + p.getId());
        assertEquals(50L, ((Number) availableAfter).longValue());

        // 验证订单状态
        Order cancelled = orderService.get(result.getOrderId());
        assertEquals(OrderService.cancelled, cancelled.getStatus());

        // 清理
        redisTemplate.delete("stock:available:" + p.getId());
        redisTemplate.delete("stock:lock:" + p.getId());
    }

    @Test
    public void testIdempotentPayment() {
        Category cat = createCategory("幂等分类");
        Product p = createProduct(cat, "幂等商品", 100f, 50);
        User user = createUser("orderUser5");

        inventoryService.ensureStockInRedis(p.getId());

        OrderItem oi = createOrderItem(user, p, 2);

        Order order = new Order();
        order.setOrderCode("PAY_" + System.currentTimeMillis());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        SettlementResult result = orderService.createOrderWithSettlement(
                order, Collections.singletonList(oi), null);

        // 第一次支付: 成功
        boolean first = orderService.processPayment(result.getOrderId());
        assertTrue(first);

        // 验证状态
        Order paid = orderService.get(result.getOrderId());
        assertEquals(OrderService.waitDelivery, paid.getStatus());

        // 第二次支付: 幂等拒绝
        boolean second = orderService.processPayment(result.getOrderId());
        assertFalse(second);

        // 验证库存只扣了一次
        Product updated = productDAO.findOne(p.getId());
        assertEquals(48, updated.getStock());

        // 清理
        redisTemplate.delete("stock:available:" + p.getId());
        redisTemplate.delete("stock:lock:" + p.getId());
        redisTemplate.delete("order:idempotent:" + order.getOrderCode());
    }

    @Test
    public void testPaymentTimeoutRelease() {
        Category cat = createCategory("超时分类");
        Product p = createProduct(cat, "超时商品", 100f, 50);
        User user = createUser("orderUser6");

        inventoryService.ensureStockInRedis(p.getId());

        OrderItem oi = createOrderItem(user, p, 2);

        Order order = new Order();
        order.setOrderCode("TIMEOUT_" + System.currentTimeMillis());
        order.setCreateDate(new Date(System.currentTimeMillis() - 31 * 60 * 1000)); // 31分钟前
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        SettlementResult result = orderService.createOrderWithSettlement(
                order, Collections.singletonList(oi), null);

        // 库存已预占
        Object availableBefore = redisTemplate.opsForValue().get("stock:available:" + p.getId());
        assertEquals(48L, ((Number) availableBefore).longValue());

        // 模拟超时取消 (直接调用 cancelOrder)
        orderService.cancelOrder(result.getOrderId());

        // 库存已释放
        Object availableAfter = redisTemplate.opsForValue().get("stock:available:" + p.getId());
        assertEquals(50L, ((Number) availableAfter).longValue());

        // 清理
        redisTemplate.delete("stock:available:" + p.getId());
        redisTemplate.delete("stock:lock:" + p.getId());
    }

    @Test
    public void testCartMergedOrder() {
        Category cat = createCategory("合并分类");
        Product p1 = createProduct(cat, "合并商品A", 100f, 100);
        Product p2 = createProduct(cat, "合并商品B", 150f, 100);
        Product p3 = createProduct(cat, "合并商品C", 200f, 100);
        User user = createUser("orderUser7");

        inventoryService.ensureStockInRedis(p1.getId());
        inventoryService.ensureStockInRedis(p2.getId());
        inventoryService.ensureStockInRedis(p3.getId());

        // 满200减30
        createPromotion("满200减30", Promotion.FULL_REDUCTION,
                200f, 30f, null, pastDate(), futureDate());

        OrderItem oi1 = createOrderItem(user, p1, 1); // 100
        OrderItem oi2 = createOrderItem(user, p2, 1); // 150
        OrderItem oi3 = createOrderItem(user, p3, 1); // 200

        Order order = new Order();
        order.setOrderCode("MERGE_" + System.currentTimeMillis());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        List<OrderItem> items = Arrays.asList(oi1, oi2, oi3);
        SettlementResult result = orderService.createOrderWithSettlement(order, items, null);

        // 原价 = 450
        assertEquals(450f, result.getTotalOriginal(), 0.01f);
        // 满减 30
        assertTrue("Should have discount", result.getTotalDiscount() >= 30f);

        // 清理
        for (Product prod : Arrays.asList(p1, p2, p3)) {
            redisTemplate.delete("stock:available:" + prod.getId());
            redisTemplate.delete("stock:lock:" + prod.getId());
        }
        redisTemplate.delete("order:timeout:" + order.getOrderCode());
    }
}
