package com.ozm.tmall.entity.pojo;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import javax.persistence.*;
import java.util.Date;

@Entity
@Table(name = "coupon")
@JsonIgnoreProperties({"handler", "hibernateLazyInitializer"})
public class Coupon {

    public static final String CATEGORY_COUPON = "CATEGORY_COUPON";
    public static final String PRODUCT_COUPON = "PRODUCT_COUPON";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private int id;

    private String name;
    private String type;

    @ManyToOne
    @JoinColumn(name = "categoryId")
    private Category category;

    @ManyToOne
    @JoinColumn(name = "productId")
    private Product product;

    private Float thresholdAmount;
    private Float discountAmount;
    private Float discountRate;
    private Integer totalCount;
    private Integer remainCount;
    private Date startTime;
    private Date endTime;
    private boolean enabled;
    private Date createDate;

    public int getId() { return id; }
    public void setId(int id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public Category getCategory() { return category; }
    public void setCategory(Category category) { this.category = category; }
    public Product getProduct() { return product; }
    public void setProduct(Product product) { this.product = product; }
    public Float getThresholdAmount() { return thresholdAmount; }
    public void setThresholdAmount(Float thresholdAmount) { this.thresholdAmount = thresholdAmount; }
    public Float getDiscountAmount() { return discountAmount; }
    public void setDiscountAmount(Float discountAmount) { this.discountAmount = discountAmount; }
    public Float getDiscountRate() { return discountRate; }
    public void setDiscountRate(Float discountRate) { this.discountRate = discountRate; }
    public Integer getTotalCount() { return totalCount; }
    public void setTotalCount(Integer totalCount) { this.totalCount = totalCount; }
    public Integer getRemainCount() { return remainCount; }
    public void setRemainCount(Integer remainCount) { this.remainCount = remainCount; }
    public Date getStartTime() { return startTime; }
    public void setStartTime(Date startTime) { this.startTime = startTime; }
    public Date getEndTime() { return endTime; }
    public void setEndTime(Date endTime) { this.endTime = endTime; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public Date getCreateDate() { return createDate; }
    public void setCreateDate(Date createDate) { this.createDate = createDate; }
}
