package com.ozm.tmall.entity.dao;

import com.ozm.tmall.entity.pojo.Order;
import com.ozm.tmall.entity.pojo.Product;
import com.ozm.tmall.entity.pojo.StockLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface StockLogDAO extends JpaRepository<StockLog, Integer> {
    List<StockLog> findByOrderAndAction(Order order, String action);
    List<StockLog> findByProduct(Product product);
}
