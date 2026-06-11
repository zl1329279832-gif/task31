package com.ozm.tmall.entity.dao;

import com.ozm.tmall.entity.pojo.Coupon;
import com.ozm.tmall.entity.pojo.User;
import com.ozm.tmall.entity.pojo.UserCoupon;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Date;
import java.util.List;

public interface UserCouponDAO extends JpaRepository<UserCoupon, Integer> {

    List<UserCoupon> findByUserAndStatus(User user, String status);

    List<UserCoupon> findByUserAndCouponAndStatus(User user, Coupon coupon, String status);

    UserCoupon findByOrderCodeAndCoupon(String orderCode, Coupon coupon);

    @Query("SELECT uc FROM UserCoupon uc WHERE uc.user = ?1 AND uc.status = 'UNUSED' " +
           "AND uc.coupon.startTime <= ?2 AND uc.coupon.endTime >= ?2")
    List<UserCoupon> findAvailableCoupons(User user, Date now);

    List<UserCoupon> findByOrderCodeAndStatus(String orderCode, String status);
}
