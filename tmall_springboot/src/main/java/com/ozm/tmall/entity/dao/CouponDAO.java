package com.ozm.tmall.entity.dao;

import com.ozm.tmall.entity.pojo.Coupon;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Date;
import java.util.List;

public interface CouponDAO extends JpaRepository<Coupon, Integer> {

    @Query("SELECT c FROM Coupon c WHERE c.enabled = true AND c.startTime <= ?1 AND c.endTime >= ?1 " +
           "AND (c.remainCount IS NULL OR c.remainCount > 0)")
    List<Coupon> findActiveCoupons(Date now);

    @Query("SELECT c FROM Coupon c WHERE c.type = 'CATEGORY_COUPON' AND c.category.id = ?1 " +
           "AND c.enabled = true AND c.startTime <= ?2 AND c.endTime >= ?2 " +
           "AND (c.remainCount IS NULL OR c.remainCount > 0)")
    List<Coupon> findActiveByCategory(int categoryId, Date now);

    @Query("SELECT c FROM Coupon c WHERE c.type = 'PRODUCT_COUPON' AND c.product.id = ?1 " +
           "AND c.enabled = true AND c.startTime <= ?2 AND c.endTime >= ?2 " +
           "AND (c.remainCount IS NULL OR c.remainCount > 0)")
    List<Coupon> findActiveByProduct(int productId, Date now);
}
