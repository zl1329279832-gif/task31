package com.ozm.tmall.entity.service;

/**
 * 订单项履约状态常量。
 * PENDING → PARTIALLY_SHIPPED → SHIPPED
 * PENDING/SHIPPED → CANCELLED (部分取消)
 * SHIPPED/PARTIALLY_SHIPPED → REFUNDED (部分退款)
 */
public final class FulfillmentStatus {
    public static final String PENDING = "PENDING";
    public static final String PARTIALLY_SHIPPED = "PARTIALLY_SHIPPED";
    public static final String SHIPPED = "SHIPPED";
    public static final String CANCELLED = "CANCELLED";
    public static final String REFUNDED = "REFUNDED";

    private FulfillmentStatus() {}
}
