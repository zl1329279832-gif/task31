package com.ozm.tmall.entity.pojo;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import javax.persistence.*;
import java.util.Date;
import java.util.List;

@Entity
@Table(name = "promotion")
@JsonIgnoreProperties({"handler", "hibernateLazyInitializer"})
public class Promotion {

    public static final String FULL_REDUCTION = "FULL_REDUCTION";
    public static final String TIME_LIMITED = "TIME_LIMITED";
    public static final String MEMBER_DISCOUNT = "MEMBER_DISCOUNT";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private int id;

    private String name;
    private String type;
    private Float thresholdAmount;
    private Float discountAmount;
    private Float discountRate;
    private Date startTime;
    private Date endTime;
    private boolean enabled;
    private Date createDate;

    @Transient
    private List<Product> products;

    public int getId() { return id; }
    public void setId(int id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public Float getThresholdAmount() { return thresholdAmount; }
    public void setThresholdAmount(Float thresholdAmount) { this.thresholdAmount = thresholdAmount; }
    public Float getDiscountAmount() { return discountAmount; }
    public void setDiscountAmount(Float discountAmount) { this.discountAmount = discountAmount; }
    public Float getDiscountRate() { return discountRate; }
    public void setDiscountRate(Float discountRate) { this.discountRate = discountRate; }
    public Date getStartTime() { return startTime; }
    public void setStartTime(Date startTime) { this.startTime = startTime; }
    public Date getEndTime() { return endTime; }
    public void setEndTime(Date endTime) { this.endTime = endTime; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public Date getCreateDate() { return createDate; }
    public void setCreateDate(Date createDate) { this.createDate = createDate; }
    public List<Product> getProducts() { return products; }
    public void setProducts(List<Product> products) { this.products = products; }
}
