package com.ozm.tmall.entity.pojo;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import javax.persistence.*;
import java.util.Date;

@Entity
@Table(name = "promotion")
@JsonIgnoreProperties({"handler", "hibernateLazyInitializer"})
public class Promotion {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private int id;

    private String name;
    private String type;
    private float thresholdAmount;
    private float reduceAmount;
    private float discountRate;
    private float couponAmount;
    private Date startDate;
    private Date endDate;
    private int enabled;
    private int priority;
    private Date createDate;

    @Transient
    private boolean active;

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public float getThresholdAmount() {
        return thresholdAmount;
    }

    public void setThresholdAmount(float thresholdAmount) {
        this.thresholdAmount = thresholdAmount;
    }

    public float getReduceAmount() {
        return reduceAmount;
    }

    public void setReduceAmount(float reduceAmount) {
        this.reduceAmount = reduceAmount;
    }

    public float getDiscountRate() {
        return discountRate;
    }

    public void setDiscountRate(float discountRate) {
        this.discountRate = discountRate;
    }

    public float getCouponAmount() {
        return couponAmount;
    }

    public void setCouponAmount(float couponAmount) {
        this.couponAmount = couponAmount;
    }

    public Date getStartDate() {
        return startDate;
    }

    public void setStartDate(Date startDate) {
        this.startDate = startDate;
    }

    public Date getEndDate() {
        return endDate;
    }

    public void setEndDate(Date endDate) {
        this.endDate = endDate;
    }

    public int getEnabled() {
        return enabled;
    }

    public void setEnabled(int enabled) {
        this.enabled = enabled;
    }

    public int getPriority() {
        return priority;
    }

    public void setPriority(int priority) {
        this.priority = priority;
    }

    public Date getCreateDate() {
        return createDate;
    }

    public void setCreateDate(Date createDate) {
        this.createDate = createDate;
    }

    public boolean isActive() {
        if (enabled != 1) return false;
        Date now = new Date();
        return startDate != null && endDate != null
                && now.after(startDate) && now.before(endDate);
    }

    public void setActive(boolean active) {
        this.active = active;
    }
}
