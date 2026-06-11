package com.ozm.tmall.web;

import java.util.List;

/**
 * 创建订单请求 DTO
 */
public class OrderCreateRequest {
    private String address;
    private String post;
    private String receiver;
    private String mobile;
    private String userMessage;
    private List<Integer> couponIds; // 选中的优惠券 ID 列表

    public String getAddress() { return address; }
    public void setAddress(String address) { this.address = address; }
    public String getPost() { return post; }
    public void setPost(String post) { this.post = post; }
    public String getReceiver() { return receiver; }
    public void setReceiver(String receiver) { this.receiver = receiver; }
    public String getMobile() { return mobile; }
    public void setMobile(String mobile) { this.mobile = mobile; }
    public String getUserMessage() { return userMessage; }
    public void setUserMessage(String userMessage) { this.userMessage = userMessage; }
    public List<Integer> getCouponIds() { return couponIds; }
    public void setCouponIds(List<Integer> couponIds) { this.couponIds = couponIds; }
}
