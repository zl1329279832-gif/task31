package com.ozm.tmall.entity.pojo;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import javax.persistence.*;
import java.util.Date;

@Entity
@Table(name = "order_item_refund")
@JsonIgnoreProperties({"handler", "hibernateLazyInitializer"})
public class OrderItemRefund {

    public static final String PENDING = "PENDING";
    public static final String COMPLETED = "COMPLETED";
    public static final String FAILED = "FAILED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private int id;

    @ManyToOne
    @JoinColumn(name = "orderItemId")
    private OrderItem orderItem;

    @ManyToOne
    @JoinColumn(name = "orderId")
    private Order order;

    private int refundQuantity;
    private float refundAmount;
    private int releasedStock;
    private Integer restoredCouponId;
    private float couponRestoreAmount;
    private String status;
    private String reason;
    private Date createDate;

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public OrderItem getOrderItem() {
        return orderItem;
    }

    public void setOrderItem(OrderItem orderItem) {
        this.orderItem = orderItem;
    }

    public Order getOrder() {
        return order;
    }

    public void setOrder(Order order) {
        this.order = order;
    }

    public int getRefundQuantity() {
        return refundQuantity;
    }

    public void setRefundQuantity(int refundQuantity) {
        this.refundQuantity = refundQuantity;
    }

    public float getRefundAmount() {
        return refundAmount;
    }

    public void setRefundAmount(float refundAmount) {
        this.refundAmount = refundAmount;
    }

    public int getReleasedStock() {
        return releasedStock;
    }

    public void setReleasedStock(int releasedStock) {
        this.releasedStock = releasedStock;
    }

    public Integer getRestoredCouponId() {
        return restoredCouponId;
    }

    public void setRestoredCouponId(Integer restoredCouponId) {
        this.restoredCouponId = restoredCouponId;
    }

    public float getCouponRestoreAmount() {
        return couponRestoreAmount;
    }

    public void setCouponRestoreAmount(float couponRestoreAmount) {
        this.couponRestoreAmount = couponRestoreAmount;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }

    public Date getCreateDate() {
        return createDate;
    }

    public void setCreateDate(Date createDate) {
        this.createDate = createDate;
    }
}
