package com.ozm.tmall.entity.dao;

import com.ozm.tmall.entity.pojo.Order;
import com.ozm.tmall.entity.pojo.OrderDiscount;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface OrderDiscountDAO extends JpaRepository<OrderDiscount, Integer> {
    List<OrderDiscount> findByOrder(Order order);
}
