package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.pojo.OrderItem;
import com.ozm.tmall.entity.pojo.OrderItemDiscount;

import java.util.*;

/**
 * 促销计算上下文，保存每个订单项的各项优惠拆分金额。
 */
public class PromotionContext {

    // orderItemId -> 当前剩余金额(用于逐层叠加计算)
    private Map<Integer, Float> remainingAmounts = new LinkedHashMap<>();

    // orderItemId -> 该订单项的优惠明细列表
    private Map<Integer, List<OrderItemDiscount>> discountBreakdown = new LinkedHashMap<>();

    public void initRemaining(List<OrderItem> items) {
        for (OrderItem oi : items) {
            float base = oi.getProduct().getPromotePrice() * oi.getNumber();
            remainingAmounts.put(oi.getId(), base);
        }
    }

    public float getRemaining(int orderItemId) {
        Float v = remainingAmounts.get(orderItemId);
        return v == null ? 0f : v;
    }

    public void applyDiscount(int orderItemId, String promotionType,
                              Integer promotionId, float discount) {
        // 扣减剩余
        float remaining = getRemaining(orderItemId);
        discount = Math.min(discount, remaining - 0.01f); // floor protection
        if (discount <= 0) return;
        remainingAmounts.put(orderItemId, remaining - discount);

        // 记录明细
        OrderItemDiscount oid = new OrderItemDiscount();
        oid.setPromotionType(promotionType);
        oid.setPromotionId(promotionId);
        oid.setDiscountAmount(Math.round(discount * 100f) / 100f);
        discountBreakdown.computeIfAbsent(orderItemId, k -> new ArrayList<>()).add(oid);
    }

    public float getTotalDiscountForItem(int orderItemId) {
        List<OrderItemDiscount> list = discountBreakdown.get(orderItemId);
        if (list == null) return 0f;
        float total = 0f;
        for (OrderItemDiscount d : list) {
            total += d.getDiscountAmount();
        }
        return Math.round(total * 100f) / 100f;
    }

    public List<OrderItemDiscount> getDiscountsForItem(int orderItemId) {
        return discountBreakdown.getOrDefault(orderItemId, Collections.emptyList());
    }

    public Map<Integer, List<OrderItemDiscount>> getAllDiscounts() {
        return discountBreakdown;
    }

    public float getTotalDiscount() {
        float total = 0f;
        for (List<OrderItemDiscount> list : discountBreakdown.values()) {
            for (OrderItemDiscount d : list) {
                total += d.getDiscountAmount();
            }
        }
        return Math.round(total * 100f) / 100f;
    }

    /**
     * 按比例拆分订单级优惠(如满减)到各订单项。
     * 最后一项吸收舍入余量，确保总额精确匹配。
     */
    public static Map<Integer, Float> proportionalSplit(
            List<OrderItem> items,
            Map<Integer, Float> remainingAmounts,
            float totalDiscount) {

        Map<Integer, Float> split = new LinkedHashMap<>();
        float sumRemaining = 0f;
        for (OrderItem oi : items) {
            sumRemaining += remainingAmounts.getOrDefault(oi.getId(), 0f);
        }
        if (sumRemaining <= 0) return split;

        float allocated = 0f;
        for (int i = 0; i < items.size(); i++) {
            OrderItem oi = items.get(i);
            float itemRemaining = remainingAmounts.getOrDefault(oi.getId(), 0f);
            float share;
            if (i == items.size() - 1) {
                share = totalDiscount - allocated;
            } else {
                share = totalDiscount * (itemRemaining / sumRemaining);
                share = Math.round(share * 100f) / 100f;
            }
            share = Math.min(share, itemRemaining - 0.01f);
            share = Math.max(share, 0f);
            split.put(oi.getId(), share);
            allocated += share;
        }
        return split;
    }
}
