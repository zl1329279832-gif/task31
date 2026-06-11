package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.CouponDAO;
import com.ozm.tmall.entity.dao.PromotionDAO;
import com.ozm.tmall.entity.dao.PromotionProductDAO;
import com.ozm.tmall.entity.pojo.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheConfig;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
@CacheConfig(cacheNames = "promotions")
public class PromotionService {

    @Autowired
    PromotionDAO promotionDAO;
    @Autowired
    PromotionProductDAO promotionProductDAO;
    @Autowired
    CouponDAO couponDAO;

    // ========== CRUD ==========

    @CacheEvict(allEntries = true)
    public void add(Promotion p) {
        promotionDAO.save(p);
    }

    @CacheEvict(allEntries = true)
    public void update(Promotion p) {
        promotionDAO.save(p);
    }

    @CacheEvict(allEntries = true)
    public void delete(int id) {
        promotionDAO.delete(id);
    }

    @Cacheable(key = "'promo-one-' + #p0")
    public Promotion get(int id) {
        return promotionDAO.findOne(id);
    }

    public List<Promotion> findActiveByProduct(int productId) {
        return promotionDAO.findActiveByProduct(productId, new Date());
    }

    public List<Promotion> findAllActive() {
        return promotionDAO.findActivePromotions(new Date());
    }

    // ========== 核心: 五层叠加促销计算引擎 ==========

    /**
     * 计算所有适用促销，返回每个订单项的优惠拆分。
     *
     * 叠加顺序: 限时折扣 → 单品券 → 分类券 → 满减(按比例拆分) → 会员折扣
     *
     * @param items           订单项列表
     * @param user            当前用户(用于会员折扣)
     * @param selectedCoupons 用户选中的优惠券(可为 null)
     */
    public PromotionContext calculatePromotions(
            List<OrderItem> items,
            User user,
            List<UserCoupon> selectedCoupons) {

        PromotionContext ctx = new PromotionContext();
        ctx.initRemaining(items);
        Date now = new Date();

        // ---- Step 1: 限时折扣 (TIME_LIMITED) ----
        for (OrderItem oi : items) {
            List<Promotion> promos = promotionDAO.findActiveByProduct(oi.getProduct().getId(), now);
            for (Promotion p : promos) {
                if (Promotion.TIME_LIMITED.equals(p.getType()) && p.getDiscountRate() != null) {
                    float base = oi.getProduct().getPromotePrice() * oi.getNumber();
                    float discount = base * (1f - p.getDiscountRate());
                    ctx.applyDiscount(oi.getId(), OrderItemDiscount.TIME_LIMITED, p.getId(), discount);
                }
            }
        }

        // ---- Step 2: 单品券 (PRODUCT_COUPON) ----
        if (selectedCoupons != null) {
            for (OrderItem oi : items) {
                for (UserCoupon uc : selectedCoupons) {
                    Coupon coupon = uc.getCoupon();
                    if (!Coupon.PRODUCT_COUPON.equals(coupon.getType())) continue;
                    if (coupon.getProduct() == null || coupon.getProduct().getId() != oi.getProduct().getId()) continue;
                    if (now.before(coupon.getStartTime()) || now.after(coupon.getEndTime())) continue;

                    float remaining = ctx.getRemaining(oi.getId());
                    if (coupon.getThresholdAmount() != null && remaining < coupon.getThresholdAmount()) continue;

                    float discount = 0f;
                    if (coupon.getDiscountAmount() != null) {
                        discount = coupon.getDiscountAmount();
                    } else if (coupon.getDiscountRate() != null) {
                        discount = remaining * (1f - coupon.getDiscountRate());
                    }
                    ctx.applyDiscount(oi.getId(), OrderItemDiscount.PRODUCT_COUPON, coupon.getId(), discount);
                }
            }
        } else {
            // 无选中优惠券时，自动应用最优单品券
            for (OrderItem oi : items) {
                List<Coupon> coupons = couponDAO.findActiveByProduct(oi.getProduct().getId(), now);
                for (Coupon coupon : coupons) {
                    float remaining = ctx.getRemaining(oi.getId());
                    if (coupon.getThresholdAmount() != null && remaining < coupon.getThresholdAmount()) continue;
                    float discount = 0f;
                    if (coupon.getDiscountAmount() != null) {
                        discount = coupon.getDiscountAmount();
                    } else if (coupon.getDiscountRate() != null) {
                        discount = remaining * (1f - coupon.getDiscountRate());
                    }
                    ctx.applyDiscount(oi.getId(), OrderItemDiscount.PRODUCT_COUPON, coupon.getId(), discount);
                    break; // 每个商品只用一张单品券
                }
            }
        }

        // ---- Step 3: 分类券 (CATEGORY_COUPON) ----
        if (selectedCoupons != null) {
            for (OrderItem oi : items) {
                for (UserCoupon uc : selectedCoupons) {
                    Coupon coupon = uc.getCoupon();
                    if (!Coupon.CATEGORY_COUPON.equals(coupon.getType())) continue;
                    if (coupon.getCategory() == null || oi.getProduct().getCategory() == null) continue;
                    if (coupon.getCategory().getId() != oi.getProduct().getCategory().getId()) continue;
                    if (now.before(coupon.getStartTime()) || now.after(coupon.getEndTime())) continue;

                    float remaining = ctx.getRemaining(oi.getId());
                    if (coupon.getThresholdAmount() != null && remaining < coupon.getThresholdAmount()) continue;

                    float discount = 0f;
                    if (coupon.getDiscountAmount() != null) {
                        discount = coupon.getDiscountAmount();
                    } else if (coupon.getDiscountRate() != null) {
                        discount = remaining * (1f - coupon.getDiscountRate());
                    }
                    ctx.applyDiscount(oi.getId(), OrderItemDiscount.CATEGORY_COUPON, coupon.getId(), discount);
                }
            }
        } else {
            // 自动应用最优分类券
            Set<Integer> processedCategories = new HashSet<>();
            for (OrderItem oi : items) {
                if (oi.getProduct().getCategory() == null) continue;
                int cid = oi.getProduct().getCategory().getId();
                if (processedCategories.contains(cid)) continue;
                List<Coupon> coupons = couponDAO.findActiveByCategory(cid, now);
                for (Coupon coupon : coupons) {
                    float remaining = ctx.getRemaining(oi.getId());
                    if (coupon.getThresholdAmount() != null && remaining < coupon.getThresholdAmount()) continue;
                    float discount = 0f;
                    if (coupon.getDiscountAmount() != null) {
                        discount = coupon.getDiscountAmount();
                    } else if (coupon.getDiscountRate() != null) {
                        discount = remaining * (1f - coupon.getDiscountRate());
                    }
                    ctx.applyDiscount(oi.getId(), OrderItemDiscount.CATEGORY_COUPON, coupon.getId(), discount);
                    break;
                }
                processedCategories.add(cid);
            }
        }

        // ---- Step 4: 满减 (FULL_REDUCTION) — 订单级, 按比例拆分到各订单项 ----
        List<Promotion> fullReductions = findAllActive();
        for (Promotion p : fullReductions) {
            if (!Promotion.FULL_REDUCTION.equals(p.getType())) continue;
            if (p.getThresholdAmount() == null || p.getDiscountAmount() == null) continue;

            // 收集参与此满减的订单项及其 remaining
            Map<Integer, Float> participatingRemaining = new LinkedHashMap<>();
            for (OrderItem oi : items) {
                float remaining = ctx.getRemaining(oi.getId());
                if (remaining > 0) {
                    participatingRemaining.put(oi.getId(), remaining);
                }
            }

            float sumRemaining = 0f;
            for (Float v : participatingRemaining.values()) sumRemaining += v;

            if (sumRemaining >= p.getThresholdAmount()) {
                float totalDiscount = Math.min(p.getDiscountAmount(), sumRemaining - 0.01f * items.size());
                Map<Integer, Float> split = PromotionContext.proportionalSplit(
                        items, participatingRemaining, totalDiscount);
                for (Map.Entry<Integer, Float> entry : split.entrySet()) {
                    ctx.applyDiscount(entry.getKey(), OrderItemDiscount.FULL_REDUCTION, p.getId(), entry.getValue());
                }
            }
        }

        // ---- Step 5: 会员折扣 (MEMBER_DISCOUNT) — 最终百分比折扣 ----
        List<Promotion> memberPromos = findAllActive();
        for (Promotion p : memberPromos) {
            if (!Promotion.MEMBER_DISCOUNT.equals(p.getType())) continue;
            if (p.getDiscountRate() == null) continue;

            for (OrderItem oi : items) {
                float remaining = ctx.getRemaining(oi.getId());
                if (remaining <= 0.01f) continue;
                float discount = remaining * (1f - p.getDiscountRate());
                ctx.applyDiscount(oi.getId(), OrderItemDiscount.MEMBER_DISCOUNT, p.getId(), discount);
            }
        }

        return ctx;
    }
}
