package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.CouponDAO;
import com.ozm.tmall.entity.dao.UserCouponDAO;
import com.ozm.tmall.entity.pojo.Coupon;
import com.ozm.tmall.entity.pojo.User;
import com.ozm.tmall.entity.pojo.UserCoupon;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheConfig;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;
import java.util.List;

@Service
@CacheConfig(cacheNames = "coupons")
public class CouponService {

    @Autowired
    CouponDAO couponDAO;
    @Autowired
    UserCouponDAO userCouponDAO;
    @Autowired
    RedisTemplate<String, Object> redisTemplate;

    // ========== 优惠券模板 CRUD ==========

    @CacheEvict(allEntries = true)
    public void add(Coupon c) {
        couponDAO.save(c);
        // 初始化 Redis 剩余数量
        if (c.getTotalCount() != null) {
            String key = "coupon:remain:" + c.getId();
            redisTemplate.opsForValue().setIfAbsent(key, c.getRemainCount() != null ? c.getRemainCount() : c.getTotalCount());
        }
    }

    @CacheEvict(allEntries = true)
    public void update(Coupon c) {
        couponDAO.save(c);
    }

    @Cacheable(key = "'coupon-one-' + #p0")
    public Coupon get(int id) {
        return couponDAO.findOne(id);
    }

    // ========== 用户优惠券操作 ==========

    public List<UserCoupon> getAvailableCoupons(User user) {
        return userCouponDAO.findAvailableCoupons(user, new Date());
    }

    /**
     * 用户领取优惠券。通过 Redis 原子扣减 remainCount。
     * @return true = 领取成功, false = 已领完
     */
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public boolean claimCoupon(User user, int couponId) {
        Coupon coupon = couponDAO.findOne(couponId);
        if (coupon == null || !coupon.isEnabled()) return false;

        // 检查时间有效性
        Date now = new Date();
        if (now.before(coupon.getStartTime()) || now.after(coupon.getEndTime())) return false;

        // 如果有总量限制, Redis 原子扣减
        if (coupon.getTotalCount() != null) {
            String key = "coupon:remain:" + couponId;
            // 初始化
            if (Boolean.FALSE.equals(redisTemplate.hasKey(key))) {
                redisTemplate.opsForValue().setIfAbsent(key,
                        coupon.getRemainCount() != null ? coupon.getRemainCount() : coupon.getTotalCount());
            }
            Long remain = redisTemplate.opsForValue().increment(key, -1L);
            if (remain == null || remain < 0) {
                // 回滚
                redisTemplate.opsForValue().increment(key, 1L);
                return false;
            }
            // 同步 DB remainCount
            coupon.setRemainCount(remain.intValue());
            couponDAO.save(coupon);
        }

        // 创建 UserCoupon 记录
        UserCoupon uc = new UserCoupon();
        uc.setUser(user);
        uc.setCoupon(coupon);
        uc.setStatus(UserCoupon.UNUSED);
        uc.setCreateDate(new Date());
        userCouponDAO.save(uc);
        return true;
    }

    /**
     * 锁定优惠券(下单时)
     */
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public void lockCoupons(List<UserCoupon> coupons, String orderCode) {
        if (coupons == null) return;
        for (UserCoupon uc : coupons) {
            uc.setStatus(UserCoupon.LOCKED);
            uc.setOrderCode(orderCode);
            userCouponDAO.save(uc);
        }
    }

    /**
     * 消费优惠券(支付成功后)
     */
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public void consumeCoupons(String orderCode) {
        List<UserCoupon> locked = userCouponDAO.findByOrderCodeAndStatus(orderCode, UserCoupon.LOCKED);
        for (UserCoupon uc : locked) {
            uc.setStatus(UserCoupon.USED);
            uc.setUseDate(new Date());
            userCouponDAO.save(uc);
        }
    }

    /**
     * 释放优惠券(订单取消时)
     */
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public void releaseCoupons(String orderCode) {
        List<UserCoupon> locked = userCouponDAO.findByOrderCodeAndStatus(orderCode, UserCoupon.LOCKED);
        for (UserCoupon uc : locked) {
            uc.setStatus(UserCoupon.UNUSED);
            uc.setOrderCode(null);
            userCouponDAO.save(uc);

            // 回滚 Redis 剩余数量
            Coupon coupon = uc.getCoupon();
            if (coupon != null && coupon.getTotalCount() != null) {
                String key = "coupon:remain:" + coupon.getId();
                redisTemplate.opsForValue().increment(key, 1L);
            }
        }
    }

    /**
     * 根据用户和优惠券 ID 列表解析可用的 UserCoupon 对象
     */
    public List<UserCoupon> resolveUserCoupons(User user, List<Integer> couponIds) {
        if (couponIds == null || couponIds.isEmpty()) return null;
        List<UserCoupon> available = getAvailableCoupons(user);
        List<UserCoupon> result = new java.util.ArrayList<>();
        for (UserCoupon uc : available) {
            if (couponIds.contains(uc.getCoupon().getId())) {
                result.add(uc);
            }
        }
        return result.isEmpty() ? null : result;
    }

    /**
     * 基于快照回补优惠券(退款时)。
     * 即使优惠券模板已过期, 也将 UserCoupon 恢复为 UNUSED 状态,
     * 并回补 Redis 剩余数量。
     * @return 恢复的 UserCoupon, 如果未找到则返回 null
     */
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public UserCoupon restoreCouponFromSnapshot(String orderCode, int couponId) {
        Coupon coupon = couponDAO.findOne(couponId);
        if (coupon == null) return null;

        // 查找该订单使用的此优惠券
        List<UserCoupon> used = userCouponDAO.findByOrderCodeAndStatus(orderCode, UserCoupon.USED);
        UserCoupon target = null;
        for (UserCoupon uc : used) {
            if (uc.getCoupon().getId() == couponId) {
                target = uc;
                break;
            }
        }

        if (target == null) return null;

        // 恢复为 UNUSED
        target.setStatus(UserCoupon.UNUSED);
        target.setOrderCode(null);
        target.setUseDate(null);
        userCouponDAO.save(target);

        // 回补 Redis 剩余数量
        if (coupon.getTotalCount() != null) {
            String key = "coupon:remain:" + coupon.getId();
            redisTemplate.opsForValue().increment(key, 1L);
        }

        return target;
    }
}
