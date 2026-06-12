package com.ozm.tmall;

import com.ozm.tmall.entity.pojo.*;
import com.ozm.tmall.entity.service.OrderService;
import org.junit.Test;

import java.util.*;

import static org.junit.Assert.*;

/**
 * 分阶段履约测试: 分批发货、部分取消、购物车合并下单
 */
public class FulfillmentServiceTest extends BaseTest {

    // ===== 测试 1: 分批发货 — 部分发货再全部完成 =====

    @Test
    public void testBatchShipPartialThenComplete() {
        Category cat = createCategory("分批发货分类");
        Product p = createProduct(cat, "分批发货商品", 100f, 50);
        User user = createUser("shipUser1");

        Order order = createPaidOrder(user, p, 5);

        // 验证初始履约状态
        List<OrderItem> items = orderItemService.listByOrder(order);
        assertEquals(1, items.size());
        OrderItem oi = items.get(0);
        assertEquals(OrderItem.FS_PENDING, oi.getFulfillmentStatus());
        assertEquals(0, oi.getShippedQuantity());

        // 第一批: 发货 2 件
        Map<Integer, Integer> batch1 = new HashMap<>();
        batch1.put(oi.getId(), 2);
        fulfillmentService.shipBatch(order.getId(), batch1);

        OrderItem updated = orderItemService.get(oi.getId());
        assertEquals(OrderItem.FS_PARTIALLY_SHIPPED, updated.getFulfillmentStatus());
        assertEquals(2, updated.getShippedQuantity());

        // 订单仍为 waitDelivery
        Order orderAfterBatch1 = orderService.get(order.getId());
        assertEquals(OrderService.waitDelivery, orderAfterBatch1.getStatus());

        // 第二批: 发货剩余 3 件
        Map<Integer, Integer> batch2 = new HashMap<>();
        batch2.put(oi.getId(), 3);
        fulfillmentService.shipBatch(order.getId(), batch2);

        OrderItem finalItem = orderItemService.get(oi.getId());
        assertEquals(OrderItem.FS_SHIPPED, finalItem.getFulfillmentStatus());
        assertEquals(5, finalItem.getShippedQuantity());

        // 全部发货后订单应转为 waitConfirm
        Order orderFinal = orderService.get(order.getId());
        assertEquals(OrderService.waitConfirm, orderFinal.getStatus());

        cleanupRedis(p, order.getOrderCode());
    }

    // ===== 测试 2: 发货数量超出订单项数量 =====

    @Test(expected = RuntimeException.class)
    public void testBatchShipExceedsQuantityThrows() {
        Category cat = createCategory("超量发货分类");
        Product p = createProduct(cat, "超量发货商品", 100f, 50);
        User user = createUser("shipUser2");

        Order order = createPaidOrder(user, p, 3);

        List<OrderItem> items = orderItemService.listByOrder(order);
        OrderItem oi = items.get(0);

        // 尝试发货 4 件 (仅 3 件)
        Map<Integer, Integer> shipment = new HashMap<>();
        shipment.put(oi.getId(), 4);
        fulfillmentService.shipBatch(order.getId(), shipment);

        cleanupRedis(p, order.getOrderCode());
    }

    // ===== 测试 3: 部分发货后取消剩余 =====

    @Test
    public void testCancelUnshippedAfterPartialShip() {
        Category cat = createCategory("部分取消分类");
        Product p = createProduct(cat, "部分取消商品", 100f, 50);
        User user = createUser("cancelUser1");

        Order order = createPaidOrder(user, p, 5);
        int originalStock = 50 - 5; // 支付后库存应为 45

        List<OrderItem> items = orderItemService.listByOrder(order);
        OrderItem oi = items.get(0);

        // 先发货 2 件
        Map<Integer, Integer> shipment = new HashMap<>();
        shipment.put(oi.getId(), 2);
        fulfillmentService.shipBatch(order.getId(), shipment);

        // 取消剩余 3 件
        Map<Integer, Integer> cancellation = new HashMap<>();
        cancellation.put(oi.getId(), 3);
        fulfillmentService.cancelUnshippedItems(order.getId(), cancellation);

        // 验证库存恢复: 原始 50 - 5(支付确认) + 3(取消恢复) = 48
        Product updatedProduct = productDAO.findOne(p.getId());
        assertEquals(48, updatedProduct.getStock());

        // 验证 Redis 库存
        Object available = redisTemplate.opsForValue().get("stock:available:" + p.getId());
        assertEquals(48L, ((Number) available).longValue());

        // 验证退款记录
        Order updatedOrder = orderService.get(order.getId());
        assertTrue("应有退款金额", updatedOrder.getTotalRefunded() > 0);

        cleanupRedis(p, order.getOrderCode());
    }

    // ===== 测试 4: 购物车合并多商品下单 + 分批发货 =====

    @Test
    public void testCartMergeAndBatchShip() {
        Category cat = createCategory("合并下单分类");
        Product p1 = createProduct(cat, "合并商品A", 100f, 50);
        Product p2 = createProduct(cat, "合并商品B", 80f, 50);
        User user = createUser("mergeUser1");

        inventoryService.ensureStockInRedis(p1.getId());
        inventoryService.ensureStockInRedis(p2.getId());

        OrderItem oi1 = createOrderItem(user, p1, 3);
        OrderItem oi2 = createOrderItem(user, p2, 2);

        Order order = new Order();
        order.setOrderCode("MERGE_" + System.currentTimeMillis());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        orderService.createOrderWithSettlement(order, Arrays.asList(oi1, oi2), null);
        orderService.processPayment(order.getId());

        // 验证两个订单项都有快照价格
        OrderItem loaded1 = orderItemService.get(oi1.getId());
        OrderItem loaded2 = orderItemService.get(oi2.getId());
        assertEquals(100f, loaded1.getSnapshotUnitPrice(), 0.01f);
        assertEquals(80f, loaded2.getSnapshotUnitPrice(), 0.01f);

        // 只发货商品A, 商品B保持 PENDING
        Map<Integer, Integer> shipment = new HashMap<>();
        shipment.put(oi1.getId(), 3);
        fulfillmentService.shipBatch(order.getId(), shipment);

        OrderItem afterShip1 = orderItemService.get(oi1.getId());
        OrderItem afterShip2 = orderItemService.get(oi2.getId());
        assertEquals(OrderItem.FS_SHIPPED, afterShip1.getFulfillmentStatus());
        assertEquals(OrderItem.FS_PENDING, afterShip2.getFulfillmentStatus());

        // 订单应仍为 waitDelivery (商品B未发)
        Order orderAfter = orderService.get(order.getId());
        assertEquals(OrderService.waitDelivery, orderAfter.getStatus());

        cleanupRedis(p1, order.getOrderCode());
        cleanupRedis(p2, null);
    }
}
