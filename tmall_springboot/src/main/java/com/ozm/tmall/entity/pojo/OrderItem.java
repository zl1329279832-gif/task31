package com.ozm.tmall.entity.pojo;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import javax.persistence.*;

@Entity
@Table(name = "orderitem")
@JsonIgnoreProperties({ "handler","hibernateLazyInitializer" })
public class OrderItem {

    public static final String FS_PENDING = "PENDING";
    public static final String FS_PARTIALLY_SHIPPED = "PARTIALLY_SHIPPED";
    public static final String FS_SHIPPED = "SHIPPED";
    public static final String FS_CANCELLED = "CANCELLED";
    public static final String FS_REFUNDED = "REFUNDED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private int id;


    //一个用户的订单列中可能存在多个商品
    @ManyToOne
    @JoinColumn(name="pid")
    private Product product;

    @ManyToOne
    @JoinColumn(name="oid")
    private Order order;

    @ManyToOne
    @JoinColumn(name="uid")

    private User user;
    //商品订单购买数量
    private int number;

    // 促销结算字段
    private float originalSubtotal;
    private float totalDiscount;
    private float actualPayment;
    private int reservedStock;

    // 履约状态与分批发货
    private String fulfillmentStatus;
    private int shippedQuantity;

    // 价格快照 (下单时冻结)
    private float snapshotUnitPrice;
    private float snapshotOriginalUnitPrice;

    @Version
    private int version;
    public int getNumber() {
        return number;
    }
    public void setNumber(int number) {
        this.number = number;
    }
    public Product getProduct() {
        return product;
    }
    public void setProduct(Product product) {
        this.product = product;
    }
    public Order getOrder() {
        return order;
    }
    public void setOrder(Order order) {
        this.order = order;
    }
    public User getUser() {
        return user;
    }
    public void setUser(User user) {
        this.user = user;
    }
    public int getId() {
        return id;
    }
    public void setId(int id) {
        this.id = id;
    }

    public float getOriginalSubtotal() {
        return originalSubtotal;
    }

    public void setOriginalSubtotal(float originalSubtotal) {
        this.originalSubtotal = originalSubtotal;
    }

    public float getTotalDiscount() {
        return totalDiscount;
    }

    public void setTotalDiscount(float totalDiscount) {
        this.totalDiscount = totalDiscount;
    }

    public float getActualPayment() {
        return actualPayment;
    }

    public void setActualPayment(float actualPayment) {
        this.actualPayment = actualPayment;
    }

    public int getReservedStock() {
        return reservedStock;
    }

    public void setReservedStock(int reservedStock) {
        this.reservedStock = reservedStock;
    }

    public String getFulfillmentStatus() {
        return fulfillmentStatus;
    }

    public void setFulfillmentStatus(String fulfillmentStatus) {
        this.fulfillmentStatus = fulfillmentStatus;
    }

    public int getShippedQuantity() {
        return shippedQuantity;
    }

    public void setShippedQuantity(int shippedQuantity) {
        this.shippedQuantity = shippedQuantity;
    }

    public float getSnapshotUnitPrice() {
        return snapshotUnitPrice;
    }

    public void setSnapshotUnitPrice(float snapshotUnitPrice) {
        this.snapshotUnitPrice = snapshotUnitPrice;
    }

    public float getSnapshotOriginalUnitPrice() {
        return snapshotOriginalUnitPrice;
    }

    public void setSnapshotOriginalUnitPrice(float snapshotOriginalUnitPrice) {
        this.snapshotOriginalUnitPrice = snapshotOriginalUnitPrice;
    }

    public int getVersion() {
        return version;
    }

}
