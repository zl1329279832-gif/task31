package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.OrderItemDiscountDAO;
import com.ozm.tmall.entity.dao.OrderItemRefundDAO;
import com.ozm.tmall.entity.pojo.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheConfig;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;
import java.util.List;

@Service
@CacheConfig(cacheNames = "refunds")
public class RefundService {

    @Autowired
    OrderItemRefundDAO orderItemRefundDAO;
    @Autowired
    OrderItemService orderItemService;
    @Autowired
    OrderService orderService;
    @Autowired
    InventoryService inventoryService;
    @Autowired
    CouponService couponService;
    @Autowired
    OrderItemDiscountDAO orderItemDiscountDAO;

    /**
     * 处理部分退款。
     * 按快照价格比例计算退款金额, 恢复库存, 全额退款时回补优惠券。
     *
     * @param orderItemId    订单项 ID
     * @param refundQuantity 退款数量
     * @param reason         退款原因
     * @return 退款记录
     */
    @CacheEvict(allEntries = true)
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public OrderItemRefund processPartialRefund(int orderItemId, int refundQuantity, String reason) {
        OrderItem oi = orderItemService.get(orderItemId);
        if (oi == null || oi.getOrder() == null) {
            throw new RuntimeException("订单项不存在");
        }

        Order order = orderService.get(oi.getOrder().getId());
        if (order == null) {
            throw new RuntimeException("订单不存在");
        }

        // 验证订单状态: 仅已支付的订单可退款
        String status = order.getStatus();
        if (!OrderService.waitDelivery.equals(status)
                && !OrderService.waitConfirm.equals(status)
                && !OrderService.waitReview.equals(status)) {
            throw new RuntimeException("订单状态不允许退款: " + status);
        }

        // 检查已退款数量
        int alreadyRefunded = orderItemRefundDAO.sumRefundedQuantityByOrderItem(oi);
        int refundable = oi.getNumber() - alreadyRefunded;
        if (refundQuantity > refundable) {
            throw new RuntimeException("退款数量超出可退数量: " + refundQuantity + " > " + refundable);
        }

        // 按比例计算退款金额
        float refundAmount = (oi.getActualPayment() / oi.getNumber()) * refundQuantity;
        refundAmount = Math.round(refundAmount * 100f) / 100f;

        // 恢复库存
        inventoryService.restoreConfirmedStock(oi.getProduct().getId(), refundQuantity);

        // 创建退款记录
        OrderItemRefund refund = new OrderItemRefund();
        refund.setOrderItem(oi);
        refund.setOrder(order);
        refund.setRefundQuantity(refundQuantity);
        refund.setRefundAmount(refundAmount);
        refund.setReleasedStock(refundQuantity);
        refund.setReason(reason);
        refund.setCreateDate(new Date());

        // 全额退款时尝试回补优惠券
        boolean isFullRefund = (refundQuantity == refundable);
        if (isFullRefund) {
            List<OrderItemDiscount> discounts = orderItemDiscountDAO.findByOrderItem(oi);
            for (OrderItemDiscount discount : discounts) {
                String type = discount.getPromotionType();
                if (OrderItemDiscount.PRODUCT_COUPON.equals(type) || OrderItemDiscount.CATEGORY_COUPON.equals(type)) {
                    UserCoupon restored = couponService.restoreCouponFromSnapshot(
                            order.getOrderCode(), discount.getPromotionId());
                    if (restored != null) {
                        refund.setRestoredCouponId(restored.getCoupon().getId());
                        refund.setCouponRestoreAmount(discount.getDiscountAmount());
                    }
                    break; // 每个订单项只回补一张券
                }
            }
        }

        refund.setStatus(OrderItemRefund.COMPLETED);
        orderItemRefundDAO.save(refund);

        // 更新订单累计退款
        order.setTotalRefunded(order.getTotalRefunded() + refundAmount);
        orderService.update(order);

        // 更新订单项履约状态
        if (isFullRefund) {
            oi.setFulfillmentStatus(OrderItem.FS_REFUNDED);
            orderItemService.update(oi);
        }

        return refund;
    }
}
