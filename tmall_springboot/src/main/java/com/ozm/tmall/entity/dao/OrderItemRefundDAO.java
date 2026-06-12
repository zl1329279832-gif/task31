package com.ozm.tmall.entity.dao;

import com.ozm.tmall.entity.pojo.Order;
import com.ozm.tmall.entity.pojo.OrderItem;
import com.ozm.tmall.entity.pojo.OrderItemRefund;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface OrderItemRefundDAO extends JpaRepository<OrderItemRefund, Integer> {

    List<OrderItemRefund> findByOrder(Order order);

    List<OrderItemRefund> findByOrderItem(OrderItem orderItem);

    List<OrderItemRefund> findByOrderItemAndStatus(OrderItem orderItem, String status);
}
