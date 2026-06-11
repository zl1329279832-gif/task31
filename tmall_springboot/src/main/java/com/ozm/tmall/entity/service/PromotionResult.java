package com.ozm.tmall.entity.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class PromotionResult {

    private float originalTotal;
    private float discountTotal;
    private float payAmount;
    private List<PromotionDetail> details = new ArrayList<>();
    private Map<Integer, Float> itemDiscountMap = new HashMap<>();

    public float getOriginalTotal() {
        return originalTotal;
    }

    public void setOriginalTotal(float originalTotal) {
        this.originalTotal = originalTotal;
    }

    public float getDiscountTotal() {
        return discountTotal;
    }

    public void setDiscountTotal(float discountTotal) {
        this.discountTotal = discountTotal;
    }

    public float getPayAmount() {
        return payAmount;
    }

    public void setPayAmount(float payAmount) {
        this.payAmount = payAmount;
    }

    public List<PromotionDetail> getDetails() {
        return details;
    }

    public void setDetails(List<PromotionDetail> details) {
        this.details = details;
    }

    public Map<Integer, Float> getItemDiscountMap() {
        return itemDiscountMap;
    }

    public void setItemDiscountMap(Map<Integer, Float> itemDiscountMap) {
        this.itemDiscountMap = itemDiscountMap;
    }

    public void addItemDiscount(int orderItemId, float amount) {
        itemDiscountMap.merge(orderItemId, amount, Float::sum);
    }

    public static class PromotionDetail {
        private int promotionId;
        private String promotionType;
        private String promotionName;
        private float discountAmount;
        private Map<Integer, Float> itemShareMap = new HashMap<>();

        public int getPromotionId() {
            return promotionId;
        }

        public void setPromotionId(int promotionId) {
            this.promotionId = promotionId;
        }

        public String getPromotionType() {
            return promotionType;
        }

        public void setPromotionType(String promotionType) {
            this.promotionType = promotionType;
        }

        public String getPromotionName() {
            return promotionName;
        }

        public void setPromotionName(String promotionName) {
            this.promotionName = promotionName;
        }

        public float getDiscountAmount() {
            return discountAmount;
        }

        public void setDiscountAmount(float discountAmount) {
            this.discountAmount = discountAmount;
        }

        public Map<Integer, Float> getItemShareMap() {
            return itemShareMap;
        }

        public void setItemShareMap(Map<Integer, Float> itemShareMap) {
            this.itemShareMap = itemShareMap;
        }
    }
}
