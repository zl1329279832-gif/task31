package com.ozm.tmall;

import com.ozm.tmall.entity.pojo.*;
import com.ozm.tmall.entity.service.OrderService;
import org.junit.Test;

import java.util.*;

import static org.junit.Assert.*;

/**
 * 价格保护测试: 提交保价申请、窗口过期、价格未降、审批通过/拒绝
 */
public class PriceProtectionServiceTest extends BaseTest {

    // ===== 测试 1: 成功提交保价申请 =====

    @Test
    public void testSubmitClaimSuccessful() {
        Category cat = createCategory("保价成功分类");
        Product p = createProduct(cat, "保价成功商品", 100f, 50);
        User user = createUser("claimUser1");

        Order order = createPaidOrder(user, p, 3);

        // 降价到 80
        p.setPromotePrice(80f);
        productDAO.save(p);

        List<OrderItem> items = orderItemService.listByOrder(order);
        OrderItem oi = items.get(0);

        // 验证快照价格
        assertEquals(100f, oi.getSnapshotUnitPrice(), 0.01f);

        // 提交保价申请
        PriceProtectionClaim claim = priceProtectionService.submitClaim(oi.getId(), user);

        assertNotNull(claim);
        assertEquals(PriceProtectionClaim.PENDING, claim.getStatus());
        assertEquals(100f, claim.getSnapshotPrice(), 0.01f);
        assertEquals(80f, claim.getCurrentPrice(), 0.01f);
        assertEquals(20f, claim.getPriceDifference(), 0.01f);
        assertEquals(3, claim.getQuantity());
        assertEquals(60f, claim.getTotalClaim(), 0.01f); // 20 * 3

        cleanupRedis(p, order.getOrderCode());
    }

    // ===== 测试 2: 保价窗口过期 =====

    @Test(expected = RuntimeException.class)
    public void testSubmitClaimAfterWindowExpires() {
        Category cat = createCategory("窗口过期分类");
        Product p = createProduct(cat, "窗口过期商品", 100f, 50);
        User user = createUser("claimUser2");

        Order order = createPaidOrder(user, p, 2);

        // 手动将保价窗口设为过去
        order = orderService.get(order.getId());
        order.setPriceProtectionExpireDate(new Date(System.currentTimeMillis() - 86400000));
        orderService.update(order);

        // 降价
        p.setPromotePrice(70f);
        productDAO.save(p);

        List<OrderItem> items = orderItemService.listByOrder(order);
        priceProtectionService.submitClaim(items.get(0).getId(), user);

        cleanupRedis(p, order.getOrderCode());
    }

    // ===== 测试 3: 价格未下降不能保价 =====

    @Test(expected = RuntimeException.class)
    public void testSubmitClaimPriceNotDropped() {
        Category cat = createCategory("未降价分类");
        Product p = createProduct(cat, "未降价商品", 100f, 50);
        User user = createUser("claimUser3");

        Order order = createPaidOrder(user, p, 2);

        // 价格不变或上涨
        p.setPromotePrice(120f);
        productDAO.save(p);

        List<OrderItem> items = orderItemService.listByOrder(order);
        priceProtectionService.submitClaim(items.get(0).getId(), user);

        cleanupRedis(p, order.getOrderCode());
    }

    // ===== 测试 4: 审批通过更新订单退款 =====

    @Test
    public void testApproveClaimUpdatesOrderRefund() {
        Category cat = createCategory("审批通过分类");
        Product p = createProduct(cat, "审批通过商品", 100f, 50);
        User user = createUser("claimUser4");

        Order order = createPaidOrder(user, p, 3);

        // 降价
        p.setPromotePrice(85f);
        productDAO.save(p);

        List<OrderItem> items = orderItemService.listByOrder(order);
        PriceProtectionClaim claim = priceProtectionService.submitClaim(items.get(0).getId(), user);
        float expectedClaim = claim.getTotalClaim(); // (100-85)*3 = 45

        // 审批通过
        boolean ok = priceProtectionService.approveClaim(claim.getId(), "同意保价");
        assertTrue("审批应成功", ok);

        // 验证订单退款已更新
        Order updatedOrder = orderService.get(order.getId());
        assertEquals(expectedClaim, updatedOrder.getTotalRefunded(), 0.01f);

        // 验证申请状态为 REFUNDED
        PriceProtectionClaim updatedClaim = priceProtectionClaimDAO.findOne(claim.getId());
        assertEquals(PriceProtectionClaim.REFUNDED, updatedClaim.getStatus());

        cleanupRedis(p, order.getOrderCode());
    }

    // ===== 测试 5: 拒绝不影响订单 =====

    @Test
    public void testRejectClaimDoesNotAffectOrder() {
        Category cat = createCategory("拒绝保价分类");
        Product p = createProduct(cat, "拒绝保价商品", 100f, 50);
        User user = createUser("claimUser5");

        Order order = createPaidOrder(user, p, 2);

        // 降价
        p.setPromotePrice(90f);
        productDAO.save(p);

        List<OrderItem> items = orderItemService.listByOrder(order);
        PriceProtectionClaim claim = priceProtectionService.submitClaim(items.get(0).getId(), user);

        // 拒绝
        boolean ok = priceProtectionService.rejectClaim(claim.getId(), "价差太小");
        assertTrue("拒绝应成功", ok);

        // 验证订单退款未变
        Order updatedOrder = orderService.get(order.getId());
        assertEquals(0f, updatedOrder.getTotalRefunded(), 0.01f);

        // 验证申请状态为 REJECTED
        PriceProtectionClaim updatedClaim = priceProtectionClaimDAO.findOne(claim.getId());
        assertEquals(PriceProtectionClaim.REJECTED, updatedClaim.getStatus());

        cleanupRedis(p, order.getOrderCode());
    }
}
