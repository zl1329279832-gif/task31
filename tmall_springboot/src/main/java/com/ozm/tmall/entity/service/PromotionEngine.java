package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.PromotionCategoryDAO;
import com.ozm.tmall.entity.dao.PromotionProductDAO;
import com.ozm.tmall.entity.pojo.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
public class PromotionEngine {

    public static final String FULL_REDUCE = "FULL_REDUCE";
    public static final String TIME_DISCOUNT = "TIME_DISCOUNT";
    public static final String CATEGORY_COUPON = "CATEGORY_COUPON";
    public static final String PRODUCT_COUPON = "PRODUCT_COUPON";
    public static final String MEMBER_DISCOUNT = "MEMBER_DISCOUNT";

    @Autowired
    PromotionService promotionService;

    @Autowired
    PromotionProductDAO promotionProductDAO;

    @Autowired
    PromotionCategoryDAO promotionCategoryDAO;

    public PromotionResult calculate(List<OrderItem> items, User user) {
        PromotionResult result = new PromotionResult();

        // Phase 1: 初始化每个item的基准价和行小计
        float originalTotal = 0;
        Map<Integer, Float> itemCurrentDiscount = new HashMap<>();
        for (OrderItem oi : items) {
            float lineTotal = oi.getProduct().getPromotePrice() * oi.getNumber();
            originalTotal += lineTotal;
            itemCurrentDiscount.put(oi.getId(), 0f);
        }
        result.setOriginalTotal(originalTotal);

        float totalDiscount = 0;

        // Phase 2: 加载所有当前有效促销
        List<Promotion> activePromotions = promotionService.listActive();

        // Phase 3: 按类型顺序计算

        // 3.1 会员折扣
        for (Promotion promo : activePromotions) {
            if (!MEMBER_DISCOUNT.equals(promo.getType())) continue;
            List<OrderItem> matched = findMatchedItems(promo, items);
            if (matched.isEmpty()) continue;

            PromotionResult.PromotionDetail detail = createDetail(promo);
            float promoDiscount = 0;

            for (OrderItem oi : matched) {
                float unitPrice = oi.getProduct().getPromotePrice();
                float discountPerUnit = unitPrice * (1 - promo.getDiscountRate());
                float itemDiscount = discountPerUnit * oi.getNumber();
                itemDiscount = round2(itemDiscount);

                itemCurrentDiscount.merge(oi.getId(), itemDiscount, Float::sum);
                result.addItemDiscount(oi.getId(), itemDiscount);
                detail.getItemShareMap().put(oi.getId(), itemDiscount);
                promoDiscount += itemDiscount;
            }

            detail.setDiscountAmount(promoDiscount);
            totalDiscount += promoDiscount;
            result.getDetails().add(detail);
        }

        // 3.2 限时折扣
        for (Promotion promo : activePromotions) {
            if (!TIME_DISCOUNT.equals(promo.getType())) continue;
            List<OrderItem> matched = findMatchedItems(promo, items);
            if (matched.isEmpty()) continue;

            PromotionResult.PromotionDetail detail = createDetail(promo);
            float promoDiscount = 0;

            for (OrderItem oi : matched) {
                float unitPrice = oi.getProduct().getPromotePrice();
                float currentDiscountPerUnit = itemCurrentDiscount.getOrDefault(oi.getId(), 0f) / oi.getNumber();
                float effectivePrice = unitPrice - currentDiscountPerUnit;
                float discountedPrice = unitPrice * promo.getDiscountRate();

                if (discountedPrice < effectivePrice) {
                    float additionalDiscount = round2((effectivePrice - discountedPrice) * oi.getNumber());
                    itemCurrentDiscount.merge(oi.getId(), additionalDiscount, Float::sum);
                    result.addItemDiscount(oi.getId(), additionalDiscount);
                    detail.getItemShareMap().put(oi.getId(), additionalDiscount);
                    promoDiscount += additionalDiscount;
                }
            }

            if (promoDiscount > 0) {
                detail.setDiscountAmount(promoDiscount);
                totalDiscount += promoDiscount;
                result.getDetails().add(detail);
            }
        }

        // 3.3 单品券
        for (Promotion promo : activePromotions) {
            if (!PRODUCT_COUPON.equals(promo.getType())) continue;
            List<OrderItem> matched = findMatchedItems(promo, items);
            if (matched.isEmpty()) continue;

            PromotionResult.PromotionDetail detail = createDetail(promo);
            float promoDiscount = 0;

            for (OrderItem oi : matched) {
                float unitPrice = oi.getProduct().getPromotePrice();
                float currentPayPerUnit = unitPrice - itemCurrentDiscount.getOrDefault(oi.getId(), 0f) / oi.getNumber();
                float maxCouponPerUnit = Math.min(promo.getCouponAmount(), currentPayPerUnit);
                if (maxCouponPerUnit <= 0) continue;

                float itemDiscount = round2(maxCouponPerUnit * oi.getNumber());
                itemCurrentDiscount.merge(oi.getId(), itemDiscount, Float::sum);
                result.addItemDiscount(oi.getId(), itemDiscount);
                detail.getItemShareMap().put(oi.getId(), itemDiscount);
                promoDiscount += itemDiscount;
            }

            if (promoDiscount > 0) {
                detail.setDiscountAmount(promoDiscount);
                totalDiscount += promoDiscount;
                result.getDetails().add(detail);
            }
        }

        // 3.4 分类券
        for (Promotion promo : activePromotions) {
            if (!CATEGORY_COUPON.equals(promo.getType())) continue;
            List<PromotionCategory> promoCats = promotionCategoryDAO.findByPromotion(promo);
            Set<Integer> categoryIds = new HashSet<>();
            for (PromotionCategory pc : promoCats) {
                categoryIds.add(pc.getCategory().getId());
            }

            List<OrderItem> matched = new ArrayList<>();
            for (OrderItem oi : items) {
                if (oi.getProduct().getCategory() != null
                        && categoryIds.contains(oi.getProduct().getCategory().getId())) {
                    matched.add(oi);
                }
            }
            if (matched.isEmpty()) continue;

            float categorySubtotal = 0;
            for (OrderItem oi : matched) {
                float lineTotal = oi.getProduct().getPromotePrice() * oi.getNumber();
                categorySubtotal += lineTotal - itemCurrentDiscount.getOrDefault(oi.getId(), 0f);
            }

            float couponDiscount = Math.min(promo.getCouponAmount(), categorySubtotal);
            if (couponDiscount <= 0) continue;

            PromotionResult.PromotionDetail detail = createDetail(promo);
            splitDiscount(couponDiscount, matched, itemCurrentDiscount, result, detail);
            detail.setDiscountAmount(couponDiscount);
            totalDiscount += couponDiscount;
            result.getDetails().add(detail);
        }

        // 3.5 满减
        for (Promotion promo : activePromotions) {
            if (!FULL_REDUCE.equals(promo.getType())) continue;

            float currentTotal = originalTotal - totalDiscount;
            if (currentTotal < promo.getThresholdAmount()) continue;

            float reduceAmount = Math.min(promo.getReduceAmount(), currentTotal);
            if (reduceAmount <= 0) continue;

            PromotionResult.PromotionDetail detail = createDetail(promo);
            splitDiscount(reduceAmount, items, itemCurrentDiscount, result, detail);
            detail.setDiscountAmount(reduceAmount);
            totalDiscount += reduceAmount;
            result.getDetails().add(detail);
        }

        // Phase 4: 构建返回结果
        result.setDiscountTotal(totalDiscount);
        float payAmount = originalTotal - totalDiscount;
        if (payAmount < 0) payAmount = 0;
        result.setPayAmount(payAmount);

        return result;
    }

    private List<OrderItem> findMatchedItems(Promotion promo, List<OrderItem> items) {
        List<OrderItem> matched = new ArrayList<>();

        List<PromotionProduct> promoProducts = promotionProductDAO.findByPromotion(promo);
        Set<Integer> productIds = new HashSet<>();
        for (PromotionProduct pp : promoProducts) {
            productIds.add(pp.getProduct().getId());
        }

        List<PromotionCategory> promoCats = promotionCategoryDAO.findByPromotion(promo);
        Set<Integer> categoryIds = new HashSet<>();
        for (PromotionCategory pc : promoCats) {
            categoryIds.add(pc.getCategory().getId());
        }

        for (OrderItem oi : items) {
            if (productIds.contains(oi.getProduct().getId())) {
                matched.add(oi);
            } else if (oi.getProduct().getCategory() != null
                    && categoryIds.contains(oi.getProduct().getCategory().getId())) {
                matched.add(oi);
            }
        }

        return matched;
    }

    private void splitDiscount(float discountToSplit, List<OrderItem> items,
                               Map<Integer, Float> itemCurrentDiscount,
                               PromotionResult result,
                               PromotionResult.PromotionDetail detail) {
        float totalPay = 0;
        for (OrderItem oi : items) {
            float lineTotal = oi.getProduct().getPromotePrice() * oi.getNumber();
            float itemPay = lineTotal - itemCurrentDiscount.getOrDefault(oi.getId(), 0f);
            totalPay += itemPay;
        }
        if (totalPay <= 0) return;

        float allocated = 0;
        for (int i = 0; i < items.size() - 1; i++) {
            OrderItem oi = items.get(i);
            float lineTotal = oi.getProduct().getPromotePrice() * oi.getNumber();
            float itemPay = lineTotal - itemCurrentDiscount.getOrDefault(oi.getId(), 0f);
            float share = round2(discountToSplit * (itemPay / totalPay));
            itemCurrentDiscount.merge(oi.getId(), share, Float::sum);
            result.addItemDiscount(oi.getId(), share);
            detail.getItemShareMap().put(oi.getId(), share);
            allocated += share;
        }

        // 最后一个item兜底
        OrderItem lastItem = items.get(items.size() - 1);
        float lastShare = discountToSplit - allocated;
        itemCurrentDiscount.merge(lastItem.getId(), lastShare, Float::sum);
        result.addItemDiscount(lastItem.getId(), lastShare);
        detail.getItemShareMap().put(lastItem.getId(), lastShare);
    }

    private PromotionResult.PromotionDetail createDetail(Promotion promo) {
        PromotionResult.PromotionDetail detail = new PromotionResult.PromotionDetail();
        detail.setPromotionId(promo.getId());
        detail.setPromotionType(promo.getType());
        detail.setPromotionName(promo.getName());
        return detail;
    }

    private float round2(float value) {
        return Math.round(value * 100) / 100.0f;
    }
}
