package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.OrderItemRefundDAO;
import com.ozm.tmall.entity.pojo.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheConfig;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * 分阶段履约服务: 分批发货、部分取消、部分退款。
 *
 * 并发安全:
 * - 所有写操作基于订单项级 CAS (fulfillmentStatus + shippedQuantity 检查)
 * - 库存释放走 Lua 原子脚本
 * - 优惠券回补基于快照, 即使原优惠券已过期也按快照金额回补
 */
@Service
@CacheConfig(cacheNames = "orders")
public class FulfillmentService {

    @Autowired
    OrderService orderService;
    @Autowired
    OrderItemService orderItemService;
    @Autowired
    InventoryService inventoryService;
    @Autowired
    CouponService couponService;
    @Autowired
    ProductService productService;
    @Autowired
    OrderItemRefundDAO orderItemRefundDAO;
    @Autowired
    RedisTemplate<String, Object> redisTemplate;

    // ==================== 分批发货 ====================

    /**
     * 对指定订单项分批发货。
     *
     * @param orderId     订单ID
     * @param shipments   Map: orderItemId -> 本次发货数量
     * @return true = 发货成功
     */
    @CacheEvict(allEntries = true)
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public boolean batchShip(int orderId, Map<Integer, Integer> shipments) {
        Order order = orderService.get(orderId);
        if (order == null) throw new RuntimeException("订单不存在");
        if (!OrderService.waitDelivery.equals(order.getStatus())) {
            throw new RuntimeException("订单状态不允许发货: " + order.getStatus());
        }

        List<OrderItem> items = orderItemService.listByOrder(order);
        Map<Integer, OrderItem> itemMap = new LinkedHashMap<>();
        for (OrderItem oi : items) {
            itemMap.put(oi.getId(), oi);
        }

        boolean anyShipped = false;
        for (Map.Entry<Integer, Integer> entry : shipments.entrySet()) {
            int itemId = entry.getKey();
            int shipQty = entry.getValue();
            OrderItem oi = itemMap.get(itemId);
            if (oi == null) throw new RuntimeException("订单项不存在: " + itemId);

            // 验证: 不能超出发货余量
            int remaining = oi.getNumber() - oi.getShippedQuantity();
            if (shipQty <= 0 || shipQty > remaining) {
                throw new RuntimeException("发货数量无效: 剩余可发 " + remaining + ", 请求 " + shipQty);
            }

            // 不能对已取消/已退款的项发货
            String fs = oi.getFulfillmentStatus();
            if (FulfillmentStatus.CANCELLED.equals(fs) || FulfillmentStatus.REFUNDED.equals(fs)) {
                throw new RuntimeException("订单项 [" + itemId + "] 状态为 " + fs + ", 不可发货");
            }

            oi.setShippedQuantity(oi.getShippedQuantity() + shipQty);
            if (oi.getShippedQuantity() >= oi.getNumber()) {
                oi.setFulfillmentStatus(FulfillmentStatus.SHIPPED);
            } else {
                oi.setFulfillmentStatus(FulfillmentStatus.PARTIALLY_SHIPPED);
            }
            orderItemService.update(oi);
            anyShipped = true;
        }

        // 检查是否所有订单项都已全部发货 (排除已取消/已退款的)
        boolean allFullyShipped = true;
        for (OrderItem oi : items) {
            if (FulfillmentStatus.CANCELLED.equals(oi.getFulfillmentStatus()) ||
                FulfillmentStatus.REFUNDED.equals(oi.getFulfillmentStatus())) {
                continue; // 已取消/退款的不算
            }
            if (oi.getShippedQuantity() < oi.getNumber()) {
                allFullyShipped = false;
                break;
            }
        }

        if (allFullyShipped) {
            order.setDeliveryDate(new Date());
            order.setStatus(OrderService.waitConfirm);
            orderService.update(order);
        }

        // 同步 ES 价格
        productService.syncPricesToES();

        return anyShipped;
    }

    // ==================== 部分取消 (支付前) ====================

    /**
     * 部分取消订单项 (仅限 waitPay 状态订单, 取消未发货的项)。
     * 释放被取消项的预占库存, 按快照回补优惠券。
     *
     * @param orderId       订单ID
     * @param cancelItemIds 要取消的订单项 ID 列表
     * @return 被取消的订单项数量
     */
    @CacheEvict(allEntries = true)
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public int partialCancel(int orderId, List<Integer> cancelItemIds) {
        Order order = orderService.get(orderId);
        if (order == null) throw new RuntimeException("订单不存在");
        if (!OrderService.waitPay.equals(order.getStatus())) {
            throw new RuntimeException("只有待支付订单可部分取消");
        }

        List<OrderItem> items = orderItemService.listByOrder(order);
        int cancelledCount = 0;
        float cancelledPayment = 0;
        float cancelledDiscount = 0;

        for (OrderItem oi : items) {
            if (!cancelItemIds.contains(oi.getId())) continue;
            if (!FulfillmentStatus.PENDING.equals(oi.getFulfillmentStatus())) {
                throw new RuntimeException("订单项 [" + oi.getId() + "] 已非 PENDING, 无法取消");
            }

            // 释放预占库存
            if (oi.getReservedStock() > 0) {
                inventoryService.releaseStock(oi.getProduct().getId(), oi.getReservedStock());
                oi.setReservedStock(0);
            }

            oi.setFulfillmentStatus(FulfillmentStatus.CANCELLED);
            orderItemService.update(oi);
            cancelledPayment += oi.getActualPayment();
            cancelledDiscount += oi.getTotalDiscount();
            cancelledCount++;
        }

        // 更新订单金额
        if (cancelledCount > 0) {
            order.setActualPayment(order.getActualPayment() - cancelledPayment);
            order.setTotalDiscount(order.getTotalDiscount() - cancelledDiscount);
            orderService.update(order);

            // 按快照回补优惠券
            couponService.restoreCouponsBySnapshot(order.getOrderCode(), cancelItemIds);
        }

        // 如果所有项都被取消, 则整单取消
        boolean allCancelled = true;
        for (OrderItem oi : items) {
            if (!FulfillmentStatus.CANCELLED.equals(oi.getFulfillmentStatus())) {
                allCancelled = false;
                break;
            }
        }
        if (allCancelled) {
            orderService.cancelOrder(orderId);
        }

        return cancelledCount;
    }

    // ==================== 部分退款 (支付后) ====================

    /**
     * 对已支付订单项执行部分退款。
     * - 计算退款金额: 按 item.actualPayment / item.number * refundQty
     * - 释放未发货库存 (已 confirm 的需要回补 available)
     * - 按比例回补优惠券 (基于快照金额, 即使券已过期)
     * - 创建退款记录
     *
     * @param orderId     订单ID
     * @param refundItems Map: orderItemId -> 退款数量
     * @param reason      退款原因
     * @return 退款记录列表
     */
    @CacheEvict(allEntries = true)
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public List<OrderItemRefund> partialRefund(int orderId, Map<Integer, Integer> refundItems, String reason) {
        Order order = orderService.get(orderId);
        if (order == null) throw new RuntimeException("订单不存在");

        // 仅已支付订单可退款
        String status = order.getStatus();
        if (OrderService.waitPay.equals(status) || OrderService.cancelled.equals(status)) {
            throw new RuntimeException("订单未支付, 不可退款");
        }

        List<OrderItem> items = orderItemService.listByOrder(order);
        Map<Integer, OrderItem> itemMap = new LinkedHashMap<>();
        for (OrderItem oi : items) {
            itemMap.put(oi.getId(), oi);
        }

        List<OrderItemRefund> refunds = new ArrayList<>();
        float totalRefundAmount = 0;

        for (Map.Entry<Integer, Integer> entry : refundItems.entrySet()) {
            int itemId = entry.getKey();
            int refundQty = entry.getValue();
            OrderItem oi = itemMap.get(itemId);
            if (oi == null) throw new RuntimeException("订单项不存在: " + itemId);

            // 验证退款数量
            int refundable = oi.getNumber() - getRefundedQuantity(oi);
            if (refundQty <= 0 || refundQty > refundable) {
                throw new RuntimeException("退款数量无效: 可退 " + refundable + ", 请求 " + refundQty);
            }

            // 计算退款金额: 按单价比例
            float unitPayment = oi.getNumber() > 0 ? oi.getActualPayment() / oi.getNumber() : 0;
            float refundAmount = Math.round(unitPayment * refundQty * 100f) / 100f;

            // 释放库存 (如果未发货部分)
            int unshippedQty = oi.getNumber() - oi.getShippedQuantity();
            int stockToRelease = Math.min(refundQty, unshippedQty);
            if (stockToRelease > 0) {
                // 已 confirm 的库存需要回补到 available (反向操作)
                inventoryService.releaseConfirmedStock(oi.getProduct().getId(), stockToRelease);
            }

            // 按比例回补优惠券 (基于快照)
            float couponRestore = 0;
            Integer restoredCouponId = null;
            if (oi.getTotalDiscount() > 0 && oi.getNumber() > 0) {
                couponRestore = Math.round((oi.getTotalDiscount() / oi.getNumber()) * refundQty * 100f) / 100f;
                // 查找该订单项关联的优惠券并回补
                restoredCouponId = couponService.restoreCouponForItem(
                        order.getOrderCode(), oi, couponRestore);
            }

            // 更新订单项履约状态
            int totalRefundedQty = getRefundedQuantity(oi) + refundQty;
            if (totalRefundedQty >= oi.getNumber()) {
                oi.setFulfillmentStatus(FulfillmentStatus.REFUNDED);
            }
            orderItemService.update(oi);

            // 创建退款记录
            OrderItemRefund refund = new OrderItemRefund();
            refund.setOrderItem(oi);
            refund.setOrder(order);
            refund.setRefundQuantity(refundQty);
            refund.setRefundAmount(refundAmount);
            refund.setReleasedStock(stockToRelease);
            refund.setRestoredCouponId(restoredCouponId);
            refund.setCouponRestoreAmount(couponRestore);
            refund.setStatus(OrderItemRefund.COMPLETED);
            refund.setReason(reason);
            refund.setCreateDate(new Date());
            orderItemRefundDAO.save(refund);
            refunds.add(refund);

            totalRefundAmount += refundAmount;
        }

        // 更新订单累计退款
        order.setTotalRefunded(order.getTotalRefunded() + totalRefundAmount);
        orderService.update(order);

        // 同步 ES
        productService.syncPricesToES();

        return refunds;
    }

    /**
     * 获取订单项已退款数量
     */
    private int getRefundedQuantity(OrderItem oi) {
        List<OrderItemRefund> existing = orderItemRefundDAO.findByOrderItem(oi);
        int total = 0;
        for (OrderItemRefund r : existing) {
            if (OrderItemRefund.COMPLETED.equals(r.getStatus())) {
                total += r.getRefundQuantity();
            }
        }
        return total;
    }
}
