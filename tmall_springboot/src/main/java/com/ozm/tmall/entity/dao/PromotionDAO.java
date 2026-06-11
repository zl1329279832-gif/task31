package com.ozm.tmall.entity.dao;

import com.ozm.tmall.entity.pojo.Promotion;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Date;
import java.util.List;

public interface PromotionDAO extends JpaRepository<Promotion, Integer> {

    @Query("SELECT p FROM Promotion p WHERE p.enabled = true AND p.startTime <= ?1 AND p.endTime >= ?1")
    List<Promotion> findActivePromotions(Date now);

    @Query("SELECT p FROM Promotion p JOIN PromotionProduct pp ON pp.promotion = p " +
           "WHERE pp.product.id = ?1 AND p.enabled = true AND p.startTime <= ?2 AND p.endTime >= ?2")
    List<Promotion> findActiveByProduct(int productId, Date now);
}
