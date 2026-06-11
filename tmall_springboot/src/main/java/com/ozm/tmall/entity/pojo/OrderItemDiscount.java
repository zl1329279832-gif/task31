package com.ozm.tmall.entity.pojo;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import javax.persistence.*;

@Entity
@Table(name = "order_item_discount")
@JsonIgnoreProperties({"handler", "hibernateLazyInitializer"})
public class OrderItemDiscount {

    public static final String FULL_REDUCTION = "FULL_REDUCTION";
    public static final String TIME_LIMITED = "TIME_LIMITED";
    public static final String CATEGORY_COUPON = "CATEGORY_COUPON";
    public static final String PRODUCT_COUPON = "PRODUCT_COUPON";
    public static final String MEMBER_DISCOUNT = "MEMBER_DISCOUNT";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private int id;

    @ManyToOne
    @JoinColumn(name = "orderItemId")
    private OrderItem orderItem;

    private String promotionType;
    private Integer promotionId;
    private float discountAmount;

    public int getId() { return id; }
    public void setId(int id) { this.id = id; }
    public OrderItem getOrderItem() { return orderItem; }
    public void setOrderItem(OrderItem orderItem) { this.orderItem = orderItem; }
    public String getPromotionType() { return promotionType; }
    public void setPromotionType(String promotionType) { this.promotionType = promotionType; }
    public Integer getPromotionId() { return promotionId; }
    public void setPromotionId(Integer promotionId) { this.promotionId = promotionId; }
    public float getDiscountAmount() { return discountAmount; }
    public void setDiscountAmount(float discountAmount) { this.discountAmount = discountAmount; }
}
