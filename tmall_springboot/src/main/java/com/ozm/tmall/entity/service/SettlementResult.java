package com.ozm.tmall.entity.service;

/**
 * 订单结算结果 DTO
 */
public class SettlementResult {

    private int orderId;
    private float totalOriginal;
    private float totalDiscount;
    private float actualPayment;

    public SettlementResult() {}

    public SettlementResult(int orderId, float totalOriginal, float totalDiscount, float actualPayment) {
        this.orderId = orderId;
        this.totalOriginal = totalOriginal;
        this.totalDiscount = totalDiscount;
        this.actualPayment = actualPayment;
    }

    public int getOrderId() { return orderId; }
    public void setOrderId(int orderId) { this.orderId = orderId; }
    public float getTotalOriginal() { return totalOriginal; }
    public void setTotalOriginal(float totalOriginal) { this.totalOriginal = totalOriginal; }
    public float getTotalDiscount() { return totalDiscount; }
    public void setTotalDiscount(float totalDiscount) { this.totalDiscount = totalDiscount; }
    public float getActualPayment() { return actualPayment; }
    public void setActualPayment(float actualPayment) { this.actualPayment = actualPayment; }
}
