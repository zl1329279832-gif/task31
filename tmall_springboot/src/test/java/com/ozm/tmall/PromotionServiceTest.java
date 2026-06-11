package com.ozm.tmall;

import com.ozm.tmall.entity.pojo.*;
import com.ozm.tmall.entity.service.PromotionContext;
import org.junit.Test;

import java.util.*;

import static org.junit.Assert.*;

public class PromotionServiceTest extends BaseTest {

    @Test
    public void testTimeLimitedDiscount() {
        Category cat = createCategory("限时折扣分类");
        Product p = createProduct(cat, "限时折扣商品", 300f, 100);
        User user = createUser("promoUser1");

        // 创建限时折扣: 9折
        Promotion promo = createPromotion("限时9折", Promotion.TIME_LIMITED,
                null, null, 0.9f, pastDate(), futureDate());

        // 关联促销和商品
        PromotionProduct pp = new PromotionProduct();
        pp.setPromotion(promo);
        pp.setProduct(p);
        promotionProductDAO.save(pp);

        OrderItem oi = createOrderItem(user, p, 1);

        List<OrderItem> items = Collections.singletonList(oi);
        PromotionContext ctx = promotionService.calculatePromotions(items, user, null);

        // discount = 300 * (1 - 0.9) = 30
        assertEquals(30f, ctx.getTotalDiscount(), 0.5f);
    }

    @Test
    public void testFullReductionThreshold() {
        Category cat = createCategory("满减分类");
        Product p1 = createProduct(cat, "满减商品A", 120f, 100);
        Product p2 = createProduct(cat, "满减商品B", 100f, 100);
        User user = createUser("promoUser2");

        // 满200减30
        createPromotion("满200减30", Promotion.FULL_REDUCTION,
                200f, 30f, null, pastDate(), futureDate());

        OrderItem oi1 = createOrderItem(user, p1, 1);
        OrderItem oi2 = createOrderItem(user, p2, 1);

        List<OrderItem> items = Arrays.asList(oi1, oi2);
        PromotionContext ctx = promotionService.calculatePromotions(items, user, null);

        // 总价 = 220, 满减30
        assertEquals(30f, ctx.getTotalDiscount(), 0.5f);
    }

    @Test
    public void testFullReductionBelowThreshold() {
        Category cat = createCategory("满减不足分类");
        Product p = createProduct(cat, "满减不足商品", 80f, 100);
        User user = createUser("promoUser3");

        // 满200减30
        createPromotion("满200减30", Promotion.FULL_REDUCTION,
                200f, 30f, null, pastDate(), futureDate());

        OrderItem oi = createOrderItem(user, p, 1);
        PromotionContext ctx = promotionService.calculatePromotions(
                Collections.singletonList(oi), user, null);

        // 80 < 200, 不应触发满减
        assertEquals(0f, ctx.getTotalDiscount(), 0.01f);
    }

    @Test
    public void testCategoryCoupon() {
        Category cat = createCategory("分类券分类");
        Product p = createProduct(cat, "分类券商品", 200f, 100);
        User user = createUser("promoUser4");

        Coupon coupon = createCoupon("分类减20", Coupon.CATEGORY_COUPON, cat, null,
                100f, 20f, null);

        UserCoupon uc = new UserCoupon();
        uc.setUser(user);
        uc.setCoupon(coupon);
        uc.setStatus(UserCoupon.UNUSED);
        uc.setCreateDate(new Date());
        userCouponDAO.save(uc);

        OrderItem oi = createOrderItem(user, p, 1);
        List<UserCoupon> coupons = Collections.singletonList(uc);

        PromotionContext ctx = promotionService.calculatePromotions(
                Collections.singletonList(oi), user, coupons);

        assertTrue(ctx.getTotalDiscount() >= 20f);
    }

    @Test
    public void testProductCoupon() {
        Category cat = createCategory("单品券分类");
        Product p = createProduct(cat, "单品券商品", 150f, 100);
        User user = createUser("promoUser5");

        Coupon coupon = createCoupon("单品减15", Coupon.PRODUCT_COUPON, null, p,
                null, 15f, null);

        UserCoupon uc = new UserCoupon();
        uc.setUser(user);
        uc.setCoupon(coupon);
        uc.setStatus(UserCoupon.UNUSED);
        uc.setCreateDate(new Date());
        userCouponDAO.save(uc);

        OrderItem oi = createOrderItem(user, p, 1);
        PromotionContext ctx = promotionService.calculatePromotions(
                Collections.singletonList(oi), user, Collections.singletonList(uc));

        assertTrue(ctx.getTotalDiscount() >= 15f);
    }

    @Test
    public void testMemberDiscount() {
        Category cat = createCategory("会员折扣分类");
        Product p = createProduct(cat, "会员折扣商品", 200f, 100);
        User user = createUser("promoUser6");

        // 会员折扣: 95折
        createPromotion("会员95折", Promotion.MEMBER_DISCOUNT,
                null, null, 0.95f, pastDate(), futureDate());

        OrderItem oi = createOrderItem(user, p, 1);
        PromotionContext ctx = promotionService.calculatePromotions(
                Collections.singletonList(oi), user, null);

        // discount = 200 * (1 - 0.95) = 10
        assertEquals(10f, ctx.getTotalDiscount(), 0.5f);
    }

    @Test
    public void testStackAllPromotions() {
        Category cat = createCategory("叠加分类");
        Product p = createProduct(cat, "叠加商品", 300f, 100);
        User user = createUser("promoUser7");

        // 限时折扣 9折
        Promotion timeLimited = createPromotion("限时9折", Promotion.TIME_LIMITED,
                null, null, 0.9f, pastDate(), futureDate());
        PromotionProduct pp = new PromotionProduct();
        pp.setPromotion(timeLimited);
        pp.setProduct(p);
        promotionProductDAO.save(pp);

        // 单品券 满200减20
        Coupon productCoupon = createCoupon("单品减20", Coupon.PRODUCT_COUPON, null, p,
                200f, 20f, null);
        UserCoupon uc = new UserCoupon();
        uc.setUser(user);
        uc.setCoupon(productCoupon);
        uc.setStatus(UserCoupon.UNUSED);
        uc.setCreateDate(new Date());
        userCouponDAO.save(uc);

        // 分类券 满100减10
        Coupon catCoupon = createCoupon("分类减10", Coupon.CATEGORY_COUPON, cat, null,
                100f, 10f, null);
        UserCoupon uc2 = new UserCoupon();
        uc2.setUser(user);
        uc2.setCoupon(catCoupon);
        uc2.setStatus(UserCoupon.UNUSED);
        uc2.setCreateDate(new Date());
        userCouponDAO.save(uc2);

        // 会员折扣 95折
        createPromotion("会员95折", Promotion.MEMBER_DISCOUNT,
                null, null, 0.95f, pastDate(), futureDate());

        OrderItem oi = createOrderItem(user, p, 1);
        List<UserCoupon> coupons = Arrays.asList(uc, uc2);

        PromotionContext ctx = promotionService.calculatePromotions(
                Collections.singletonList(oi), user, coupons);

        // 叠加计算:
        // Step 1: 限时折扣 = 300 * 0.1 = 30, remaining = 270
        // Step 2: 单品券 = 20, remaining = 250
        // Step 3: 分类券 = 10, remaining = 240
        // Step 5: 会员折扣 = 240 * 0.05 = 12, remaining = 228
        // Total discount = 30 + 20 + 10 + 12 = 72
        float totalDiscount = ctx.getTotalDiscount();
        assertTrue("Total discount should be around 72, got: " + totalDiscount,
                totalDiscount >= 70f && totalDiscount <= 74f);
    }

    @Test
    public void testDiscountFloorProtection() {
        Category cat = createCategory("地板保护分类");
        Product p = createProduct(cat, "地板保护商品", 10f, 100);
        User user = createUser("promoUser8");

        // 叠加多个折扣, 确保最终价不低于 0.01
        createPromotion("超大满减", Promotion.FULL_REDUCTION,
                1f, 9f, null, pastDate(), futureDate());
        createPromotion("会员1折", Promotion.MEMBER_DISCOUNT,
                null, null, 0.1f, pastDate(), futureDate());

        OrderItem oi = createOrderItem(user, p, 1);
        PromotionContext ctx = promotionService.calculatePromotions(
                Collections.singletonList(oi), user, null);

        // 确保优惠不超过商品价值 - 0.01
        assertTrue(ctx.getTotalDiscount() < 10f);
    }

    @Test
    public void testProportionalSplitRounding() {
        // 模拟3个商品按比例拆分满减
        Category cat = createCategory("拆分分类");
        Product p1 = createProduct(cat, "拆分A", 100f, 100);
        Product p2 = createProduct(cat, "拆分B", 150f, 100);
        Product p3 = createProduct(cat, "拆分C", 200f, 100);
        User user = createUser("promoUser9");

        OrderItem oi1 = createOrderItem(user, p1, 1);
        OrderItem oi2 = createOrderItem(user, p2, 1);
        OrderItem oi3 = createOrderItem(user, p3, 1);

        List<OrderItem> items = Arrays.asList(oi1, oi2, oi3);

        // 满200减50
        createPromotion("满200减50", Promotion.FULL_REDUCTION,
                200f, 50f, null, pastDate(), futureDate());

        PromotionContext ctx = promotionService.calculatePromotions(items, user, null);

        // 总优惠应该精确等于 50
        float total = ctx.getTotalDiscount();
        assertEquals(50f, total, 0.5f);
    }

    @Test
    public void testExpiredPromotionIgnored() {
        Category cat = createCategory("过期分类");
        Product p = createProduct(cat, "过期商品", 200f, 100);
        User user = createUser("promoUser10");

        // 已过期的促销
        createPromotion("已过期", Promotion.TIME_LIMITED,
                null, null, 0.5f,
                new Date(System.currentTimeMillis() - 172800000),
                new Date(System.currentTimeMillis() - 86400000));

        OrderItem oi = createOrderItem(user, p, 1);
        PromotionContext ctx = promotionService.calculatePromotions(
                Collections.singletonList(oi), user, null);

        assertEquals(0f, ctx.getTotalDiscount(), 0.01f);
    }
}
