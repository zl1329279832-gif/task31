package com.ozm.tmall.entity.dao;

import com.ozm.tmall.entity.pojo.OrderItem;
import com.ozm.tmall.entity.pojo.OrderItemDiscount;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface OrderItemDiscountDAO extends JpaRepository<OrderItemDiscount, Integer> {
    List<OrderItemDiscount> findByOrderItem(OrderItem orderItem);
    void deleteByOrderItem(OrderItem orderItem);
}
