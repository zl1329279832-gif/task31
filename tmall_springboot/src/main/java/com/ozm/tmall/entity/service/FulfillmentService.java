package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.OrderItemDAO;
import com.ozm.tmall.entity.dao.OrderItemRefundDAO;
import com.ozm.tmall.entity.pojo.Order;
import com.ozm.tmall.entity.pojo.OrderItem;
import com.ozm.tmall.entity.pojo.OrderItemRefund;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheConfig;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

@Service
@CacheConfig(cacheNames = "fulfillment")
public class FulfillmentService {

    @Autowired
    OrderItemDAO orderItemDAO;
    @Autowired
    OrderItemService orderItemService;
    @Autowired
    OrderService orderService;
    @Autowired
    InventoryService inventoryService;
    @Autowired
    OrderItemRefundDAO orderItemRefundDAO;

    /**
     * 分批发货。
     * 验证: 订单状态为 waitDelivery, 订单项为 PENDING 或 PARTIALLY_SHIPPED,
     * shippedQuantity + batchQty <= item.number
     *
     * @param orderId       订单 ID
     * @param itemShipments 订单项ID -> 本次发货数量
     */
    @CacheEvict(allEntries = true)
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public void shipBatch(int orderId, Map<Integer, Integer> itemShipments) {
        Order order = orderService.get(orderId);
        if (order == null) {
            throw new RuntimeException("订单不存在");
        }
        String status = order.getStatus();
        if (!OrderService.waitDelivery.equals(status) && !OrderService.waitConfirm.equals(status)) {
            throw new RuntimeException("订单状态不允许发货: " + status);
        }

        for (Map.Entry<Integer, Integer> entry : itemShipments.entrySet()) {
            int orderItemId = entry.getKey();
            int quantity = entry.getValue();

            OrderItem oi = orderItemService.get(orderItemId);
            if (oi == null || oi.getOrder() == null || oi.getOrder().getId() != orderId) {
                throw new RuntimeException("订单项不属于该订单: " + orderItemId);
            }

            String fs = oi.getFulfillmentStatus();
            if (!OrderItem.FS_PENDING.equals(fs) && !OrderItem.FS_PARTIALLY_SHIPPED.equals(fs)) {
                throw new RuntimeException("订单项状态不允许发货: " + fs);
            }

            int newShipped = oi.getShippedQuantity() + quantity;
            if (newShipped > oi.getNumber()) {
                throw new RuntimeException("发货数量超出订单项数量: " + newShipped + " > " + oi.getNumber());
            }

            String newStatus = (newShipped == oi.getNumber()) ? OrderItem.FS_SHIPPED : OrderItem.FS_PARTIALLY_SHIPPED;
            oi.setShippedQuantity(newShipped);
            oi.setFulfillmentStatus(newStatus);
            orderItemService.update(oi);
        }

        // 检查是否全部发货完毕, 如果是则订单转为 waitConfirm
        checkAndTransitionOrder(order);
    }

    /**
     * 取消未发货部分(支付后)。
     * 释放已确认库存, 创建退款记录。
     *
     * @param orderId           订单 ID
     * @param itemCancellations 订单项ID -> 取消数量
     */
    @CacheEvict(allEntries = true)
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public void cancelUnshippedItems(int orderId, Map<Integer, Integer> itemCancellations) {
        Order order = orderService.get(orderId);
        if (order == null) {
            throw new RuntimeException("订单不存在");
        }
        if (!OrderService.waitDelivery.equals(order.getStatus())) {
            throw new RuntimeException("订单状态不允许取消订单项: " + order.getStatus());
        }

        float totalRefundAmount = 0f;

        for (Map.Entry<Integer, Integer> entry : itemCancellations.entrySet()) {
            int orderItemId = entry.getKey();
            int cancelQty = entry.getValue();

            OrderItem oi = orderItemService.get(orderItemId);
            if (oi == null || oi.getOrder() == null || oi.getOrder().getId() != orderId) {
                throw new RuntimeException("订单项不属于该订单: " + orderItemId);
            }

            String fs = oi.getFulfillmentStatus();
            if (!OrderItem.FS_PENDING.equals(fs) && !OrderItem.FS_PARTIALLY_SHIPPED.equals(fs)) {
                throw new RuntimeException("订单项状态不允许取消: " + fs);
            }

            int unshipped = oi.getNumber() - oi.getShippedQuantity();
            if (cancelQty > unshipped) {
                throw new RuntimeException("取消数量超出未发货数量: " + cancelQty + " > " + unshipped);
            }

            // 恢复已确认库存
            inventoryService.restoreConfirmedStock(oi.getProduct().getId(), cancelQty);

            // 计算退款金额(按比例)
            float refundAmount = (oi.getActualPayment() / oi.getNumber()) * cancelQty;
            refundAmount = Math.round(refundAmount * 100f) / 100f;
            totalRefundAmount += refundAmount;

            // 更新履约状态
            if (cancelQty == unshipped) {
                if (oi.getShippedQuantity() == 0) {
                    oi.setFulfillmentStatus(OrderItem.FS_CANCELLED);
                }
                // 如果部分已发货, 状态保持 PARTIALLY_SHIPPED
            }
            orderItemService.update(oi);

            // 创建退款记录
            OrderItemRefund refund = new OrderItemRefund();
            refund.setOrderItem(oi);
            refund.setOrder(order);
            refund.setRefundQuantity(cancelQty);
            refund.setRefundAmount(refundAmount);
            refund.setReleasedStock(cancelQty);
            refund.setStatus(OrderItemRefund.COMPLETED);
            refund.setReason("取消未发货部分");
            refund.setCreateDate(new java.util.Date());
            orderItemRefundDAO.save(refund);
        }

        // 更新订单累计退款
        order.setTotalRefunded(order.getTotalRefunded() + totalRefundAmount);
        orderService.update(order);

        // 检查是否全部取消
        checkAllCancelled(order);
    }

    /**
     * 检查订单所有项是否已全部发货, 如果是则转为 waitConfirm
     */
    private void checkAndTransitionOrder(Order order) {
        List<OrderItem> items = orderItemService.listByOrder(order);
        boolean allShipped = true;
        for (OrderItem oi : items) {
            if (!OrderItem.FS_SHIPPED.equals(oi.getFulfillmentStatus())
                    && !OrderItem.FS_CANCELLED.equals(oi.getFulfillmentStatus())
                    && !OrderItem.FS_REFUNDED.equals(oi.getFulfillmentStatus())) {
                allShipped = false;
                break;
            }
        }
        if (allShipped) {
            order.setStatus(OrderService.waitConfirm);
            order.setDeliveryDate(new java.util.Date());
            orderService.update(order);
        }
    }

    /**
     * 检查是否全部订单项都已取消, 如果是则订单设为 cancelled
     */
    private void checkAllCancelled(Order order) {
        List<OrderItem> items = orderItemService.listByOrder(order);
        boolean allCancelled = true;
        for (OrderItem oi : items) {
            if (!OrderItem.FS_CANCELLED.equals(oi.getFulfillmentStatus())
                    && !OrderItem.FS_REFUNDED.equals(oi.getFulfillmentStatus())) {
                allCancelled = false;
                break;
            }
        }
        if (allCancelled) {
            order.setStatus(OrderService.cancelled);
            orderService.update(order);
        }
    }
}
