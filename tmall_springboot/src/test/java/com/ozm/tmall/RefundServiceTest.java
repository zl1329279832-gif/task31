package com.ozm.tmall;

import com.ozm.tmall.entity.pojo.*;
import com.ozm.tmall.entity.service.OrderService;
import org.junit.Test;

import java.util.*;

import static org.junit.Assert.*;

/**
 * 部分退款测试: 退款金额计算、库存恢复、优惠券回补、多次退款
 */
public class RefundServiceTest extends BaseTest {

    // ===== 测试 1: 部分退款金额计算 =====

    @Test
    public void testPartialRefundCalculation() {
        Category cat = createCategory("退款计算分类");
        Product p = createProduct(cat, "退款计算商品", 100f, 50);
        User user = createUser("refundUser1");

        Order order = createPaidOrder(user, p, 5);
        int stockAfterPay = 45; // 50 - 5

        List<OrderItem> items = orderItemService.listByOrder(order);
        OrderItem oi = items.get(0);
        float actualPayment = oi.getActualPayment();

        // 退 2 件
        OrderItemRefund refund = refundService.processPartialRefund(oi.getId(), 2, "不想要了");

        assertNotNull(refund);
        assertEquals(2, refund.getRefundQuantity());
        assertEquals(OrderItemRefund.COMPLETED, refund.getStatus());
        assertEquals(2, refund.getReleasedStock());

        // 验证退款金额 = (actualPayment / 5) * 2
        float expectedRefund = Math.round((actualPayment / 5f) * 2 * 100f) / 100f;
        assertEquals(expectedRefund, refund.getRefundAmount(), 0.01f);

        // 验证库存恢复
        Product updated = productDAO.findOne(p.getId());
        assertEquals(stockAfterPay + 2, updated.getStock());

        // 验证 Redis
        Object available = redisTemplate.opsForValue().get("stock:available:" + p.getId());
        assertEquals((long)(stockAfterPay + 2), ((Number) available).longValue());

        cleanupRedis(p, order.getOrderCode());
    }

    // ===== 测试 2: 全额退款回补优惠券 =====

    @Test
    public void testFullItemRefundRestoresCoupon() {
        Category cat = createCategory("券回补分类");
        Product p = createProduct(cat, "券回补商品", 100f, 50);
        User user = createUser("couponRefundUser");

        // 创建单品优惠券
        Coupon coupon = createCoupon("单品券10元", Coupon.PRODUCT_COUPON, null, p,
                50f, 10f, 100);
        couponService.claimCoupon(user, coupon.getId());

        // 带优惠券下单
        inventoryService.ensureStockInRedis(p.getId());
        OrderItem oi = createOrderItem(user, p, 2);

        List<UserCoupon> userCoupons = couponService.getAvailableCoupons(user);
        assertFalse("应有可用优惠券", userCoupons.isEmpty());

        Order order = new Order();
        order.setOrderCode("COUPON_REFUND_" + System.currentTimeMillis());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        orderService.createOrderWithSettlement(order, Collections.singletonList(oi), userCoupons);
        orderService.processPayment(order.getId());

        // 验证优惠券已消费
        List<UserCoupon> afterPay = couponService.getAvailableCoupons(user);
        assertTrue("支付后优惠券应被消费", afterPay.isEmpty());

        // 全额退款
        OrderItemRefund refund = refundService.processPartialRefund(oi.getId(), 2, "全退");

        assertEquals(2, refund.getRefundQuantity());
        assertNotNull("应回补优惠券", refund.getRestoredCouponId());
        assertTrue("优惠券回补金额应 > 0", refund.getCouponRestoreAmount() > 0);

        // 验证优惠券恢复为可用
        List<UserCoupon> afterRefund = couponService.getAvailableCoupons(user);
        assertEquals("优惠券应恢复", 1, afterRefund.size());

        cleanupRedis(p, order.getOrderCode());
        redisTemplate.delete("coupon:remain:" + coupon.getId());
    }

    // ===== 测试 3: 部分退款只释放退款数量的库存 =====

    @Test
    public void testPartialRefundStockRelease() {
        Category cat = createCategory("库存释放分类");
        Product p = createProduct(cat, "库存释放商品", 100f, 20);
        User user = createUser("stockRefundUser");

        Order order = createPaidOrder(user, p, 5);
        // 支付后: DB stock=15, Redis available=15, lock=0

        // 退 1 件
        List<OrderItem> items = orderItemService.listByOrder(order);
        refundService.processPartialRefund(items.get(0).getId(), 1, "退一件");

        // DB stock 应为 16
        Product updated = productDAO.findOne(p.getId());
        assertEquals(16, updated.getStock());

        // Redis available 应为 16
        Object available = redisTemplate.opsForValue().get("stock:available:" + p.getId());
        assertEquals(16L, ((Number) available).longValue());

        cleanupRedis(p, order.getOrderCode());
    }

    // ===== 测试 4: 已取消订单不能退款 =====

    @Test(expected = RuntimeException.class)
    public void testRefundOnCancelledOrderFails() {
        Category cat = createCategory("取消退款分类");
        Product p = createProduct(cat, "取消退款商品", 100f, 50);
        User user = createUser("cancelRefundUser");

        inventoryService.ensureStockInRedis(p.getId());
        OrderItem oi = createOrderItem(user, p, 2);

        Order order = new Order();
        order.setOrderCode("CANCEL_REFUND_" + System.currentTimeMillis());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);
        orderService.createOrderWithSettlement(order, Collections.singletonList(oi), null);

        // 取消订单(未支付)
        orderService.cancelOrder(order.getId());

        // 尝试退款(应失败)
        refundService.processPartialRefund(oi.getId(), 1, "试试");

        cleanupRedis(p, order.getOrderCode());
    }

    // ===== 测试 5: 多次部分退款累计 =====

    @Test
    public void testMultiplePartialRefunds() {
        Category cat = createCategory("多次退款分类");
        Product p = createProduct(cat, "多次退款商品", 100f, 50);
        User user = createUser("multiRefundUser");

        Order order = createPaidOrder(user, p, 5);

        List<OrderItem> items = orderItemService.listByOrder(order);
        int oiId = items.get(0).getId();

        // 第一次退 1 件
        OrderItemRefund r1 = refundService.processPartialRefund(oiId, 1, "退1");
        assertEquals(1, r1.getRefundQuantity());

        // 第二次退 2 件
        OrderItemRefund r2 = refundService.processPartialRefund(oiId, 2, "退2");
        assertEquals(2, r2.getRefundQuantity());

        // 验证累计退款数
        int totalRefunded = orderItemRefundDAO.sumRefundedQuantityByOrderItem(items.get(0));
        assertEquals(3, totalRefunded);

        // 验证订单累计退款金额
        Order updatedOrder = orderService.get(order.getId());
        assertEquals(r1.getRefundAmount() + r2.getRefundAmount(), updatedOrder.getTotalRefunded(), 0.01f);

        // 验证库存: 50 - 5 + 3 = 48
        Product updatedProduct = productDAO.findOne(p.getId());
        assertEquals(48, updatedProduct.getStock());

        // 不能再退超过剩余 2 件
        try {
            refundService.processPartialRefund(oiId, 3, "超退");
            fail("应抛出异常");
        } catch (RuntimeException e) {
            assertTrue(e.getMessage().contains("超出可退数量"));
        }

        cleanupRedis(p, order.getOrderCode());
    }
}
