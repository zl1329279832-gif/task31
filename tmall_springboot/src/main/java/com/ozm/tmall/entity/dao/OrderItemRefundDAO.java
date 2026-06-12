package com.ozm.tmall.entity.dao;

import com.ozm.tmall.entity.pojo.OrderItem;
import com.ozm.tmall.entity.pojo.OrderItemRefund;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface OrderItemRefundDAO extends JpaRepository<OrderItemRefund, Integer> {

    List<OrderItemRefund> findByOrderItem(OrderItem orderItem);

    List<OrderItemRefund> findByOrderItemAndStatus(OrderItem orderItem, String status);

    @Query("SELECT COALESCE(SUM(r.refundQuantity), 0) FROM OrderItemRefund r " +
           "WHERE r.orderItem = ?1 AND r.status = 'COMPLETED'")
    int sumRefundedQuantityByOrderItem(OrderItem orderItem);
}
