package com.ozm.tmall;

import com.ozm.tmall.entity.pojo.*;
import org.junit.Test;

import java.util.Date;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class CouponServiceTest extends BaseTest {

    @Test
    public void testClaimCoupon() {
        Category cat = createCategory("领券分类");
        User user = createUser("couponUser1");
        Coupon coupon = createCoupon("限量券", Coupon.CATEGORY_COUPON, cat, null,
                50f, 10f, 100);

        // 初始化 Redis
        redisTemplate.opsForValue().set("coupon:remain:" + coupon.getId(), 100);

        boolean result = couponService.claimCoupon(user, coupon.getId());
        assertTrue(result);

        // 验证 Redis 计数减少
        Object remain = redisTemplate.opsForValue().get("coupon:remain:" + coupon.getId());
        assertEquals(99L, ((Number) remain).longValue());

        // 验证 UserCoupon 记录
        List<UserCoupon> ucs = userCouponDAO.findByUserAndStatus(user, UserCoupon.UNUSED);
        assertFalse(ucs.isEmpty());

        redisTemplate.delete("coupon:remain:" + coupon.getId());
    }

    @Test
    public void testClaimCouponExhausted() {
        Category cat = createCategory("领完分类");
        User user = createUser("couponUser2");
        Coupon coupon = createCoupon("已领完", Coupon.CATEGORY_COUPON, cat, null,
                50f, 10f, 1);
        coupon.setRemainCount(0);
        couponDAO.save(coupon);

        // Redis 设为 0
        redisTemplate.opsForValue().set("coupon:remain:" + coupon.getId(), 0);

        boolean result = couponService.claimCoupon(user, coupon.getId());
        assertFalse(result);

        redisTemplate.delete("coupon:remain:" + coupon.getId());
    }

    @Test
    public void testConcurrentClaimCoupon() throws Exception {
        Category cat = createCategory("并发领券分类");
        Coupon coupon = createCoupon("限量5张", Coupon.CATEGORY_COUPON, cat, null,
                50f, 10f, 5);

        redisTemplate.opsForValue().set("coupon:remain:" + coupon.getId(), 5);

        int threads = 20;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch latch = new CountDownLatch(threads);
        AtomicInteger successCount = new AtomicInteger(0);

        for (int i = 0; i < threads; i++) {
            final int idx = i;
            executor.submit(() -> {
                try {
                    User user = createUser("concurrentUser_" + idx);
                    if (couponService.claimCoupon(user, coupon.getId())) {
                        successCount.incrementAndGet();
                    }
                } finally {
                    latch.countDown();
                }
            });
        }
        latch.await(30, TimeUnit.SECONDS);
        executor.shutdown();

        // 恰好 5 个成功
        assertEquals(5, successCount.get());

        // Redis 剩余 0
        Object remain = redisTemplate.opsForValue().get("coupon:remain:" + coupon.getId());
        assertEquals(0L, ((Number) remain).longValue());

        redisTemplate.delete("coupon:remain:" + coupon.getId());
    }

    @Test
    public void testLockAndConsumeCoupon() {
        Category cat = createCategory("锁定消费分类");
        User user = createUser("couponUser3");
        Coupon coupon = createCoupon("锁定券", Coupon.CATEGORY_COUPON, cat, null,
                50f, 10f, 100);

        UserCoupon uc = new UserCoupon();
        uc.setUser(user);
        uc.setCoupon(coupon);
        uc.setStatus(UserCoupon.UNUSED);
        uc.setCreateDate(new Date());
        userCouponDAO.save(uc);

        // 锁定
        couponService.lockCoupons(java.util.Collections.singletonList(uc), "ORDER001");
        UserCoupon locked = userCouponDAO.findOne(uc.getId());
        assertEquals(UserCoupon.LOCKED, locked.getStatus());

        // 消费
        couponService.consumeCoupons("ORDER001");
        UserCoupon consumed = userCouponDAO.findOne(uc.getId());
        assertEquals(UserCoupon.USED, consumed.getStatus());
    }

    @Test
    public void testReleaseCouponOnCancel() {
        Category cat = createCategory("释放分类");
        User user = createUser("couponUser4");
        Coupon coupon = createCoupon("释放券", Coupon.CATEGORY_COUPON, cat, null,
                50f, 10f, 100);

        redisTemplate.opsForValue().set("coupon:remain:" + coupon.getId(), 99);

        UserCoupon uc = new UserCoupon();
        uc.setUser(user);
        uc.setCoupon(coupon);
        uc.setStatus(UserCoupon.LOCKED);
        uc.setOrderCode("CANCEL001");
        uc.setCreateDate(new Date());
        userCouponDAO.save(uc);

        // 释放
        couponService.releaseCoupons("CANCEL001");

        UserCoupon released = userCouponDAO.findOne(uc.getId());
        assertEquals(UserCoupon.UNUSED, released.getStatus());
        assertNull(released.getOrderCode());

        // Redis 计数恢复
        Object remain = redisTemplate.opsForValue().get("coupon:remain:" + coupon.getId());
        assertEquals(100L, ((Number) remain).longValue());

        redisTemplate.delete("coupon:remain:" + coupon.getId());
    }
}
