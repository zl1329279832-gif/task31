package com.ozm.tmall;

import com.ozm.tmall.entity.dao.*;
import com.ozm.tmall.entity.pojo.*;
import com.ozm.tmall.entity.service.*;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit4.SpringRunner;

import java.util.Collections;
import java.util.Date;

@RunWith(SpringRunner.class)
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
public abstract class BaseTest {

    @Autowired protected ProductDAO productDAO;
    @Autowired protected OrderDAO orderDAO;
    @Autowired protected OrderItemDAO orderItemDAO;
    @Autowired protected CategoryDAO categoryDAO;
    @Autowired protected UserDAO userDAO;
    @Autowired protected PromotionDAO promotionDAO;
    @Autowired protected PromotionProductDAO promotionProductDAO;
    @Autowired protected CouponDAO couponDAO;
    @Autowired protected UserCouponDAO userCouponDAO;
    @Autowired protected OrderItemDiscountDAO orderItemDiscountDAO;
    @Autowired protected PurchaseLimitDAO purchaseLimitDAO;
    @Autowired protected PriceProtectionClaimDAO priceProtectionClaimDAO;
    @Autowired protected OrderItemRefundDAO orderItemRefundDAO;

    @Autowired protected ProductService productService;
    @Autowired protected OrderService orderService;
    @Autowired protected OrderItemService orderItemService;
    @Autowired protected InventoryService inventoryService;
    @Autowired protected PromotionService promotionService;
    @Autowired protected CouponService couponService;
    @Autowired protected PurchaseLimitService purchaseLimitService;
    @Autowired protected FulfillmentService fulfillmentService;
    @Autowired protected RefundService refundService;
    @Autowired protected PriceProtectionService priceProtectionService;

    @Autowired protected RedisTemplate<String, Object> redisTemplate;

    protected Category createCategory(String name) {
        Category c = new Category();
        c.setName(name);
        return categoryDAO.save(c);
    }

    protected Product createProduct(Category category, String name, float promotePrice, int stock) {
        Product p = new Product();
        p.setCategory(category);
        p.setName(name);
        p.setOriginalPrice(promotePrice * 1.5f);
        p.setPromotePrice(promotePrice);
        p.setStock(stock);
        p.setCreateDate(new Date());
        return productDAO.save(p);
    }

    protected User createUser(String name) {
        User u = new User();
        u.setName(name);
        u.setPassword("test123");
        u.setSalt("salt");
        return userDAO.save(u);
    }

    protected OrderItem createOrderItem(User user, Product product, int number) {
        OrderItem oi = new OrderItem();
        oi.setUser(user);
        oi.setProduct(product);
        oi.setNumber(number);
        return orderItemDAO.save(oi);
    }

    protected Promotion createPromotion(String name, String type, Float thresholdAmount,
                                        Float discountAmount, Float discountRate,
                                        Date start, Date end) {
        Promotion p = new Promotion();
        p.setName(name);
        p.setType(type);
        p.setThresholdAmount(thresholdAmount);
        p.setDiscountAmount(discountAmount);
        p.setDiscountRate(discountRate);
        p.setStartTime(start);
        p.setEndTime(end);
        p.setEnabled(true);
        p.setCreateDate(new Date());
        return promotionDAO.save(p);
    }

    protected Coupon createCoupon(String name, String type, Category category, Product product,
                                  Float threshold, Float discountAmount, Integer totalCount) {
        Coupon c = new Coupon();
        c.setName(name);
        c.setType(type);
        c.setCategory(category);
        c.setProduct(product);
        c.setThresholdAmount(threshold);
        c.setDiscountAmount(discountAmount);
        c.setTotalCount(totalCount);
        c.setRemainCount(totalCount);
        c.setStartTime(new Date(System.currentTimeMillis() - 86400000));
        c.setEndTime(new Date(System.currentTimeMillis() + 86400000));
        c.setEnabled(true);
        c.setCreateDate(new Date());
        return couponDAO.save(c);
    }

    protected Date pastDate() {
        return new Date(System.currentTimeMillis() - 86400000);
    }

    protected Date futureDate() {
        return new Date(System.currentTimeMillis() + 86400000);
    }

    /**
     * 创建已支付的订单(含快照价格和库存确认)
     */
    protected Order createPaidOrder(User user, Product product, int qty) {
        inventoryService.ensureStockInRedis(product.getId());
        OrderItem oi = createOrderItem(user, product, qty);

        Order order = new Order();
        order.setOrderCode("PAID_" + System.currentTimeMillis() + "_" + Thread.currentThread().getId());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitPay);

        orderService.createOrderWithSettlement(order, Collections.singletonList(oi), null);
        orderService.processPayment(order.getId());
        return order;
    }

    protected void cleanupRedis(Product p, String orderCode) {
        redisTemplate.delete("stock:available:" + p.getId());
        redisTemplate.delete("stock:lock:" + p.getId());
        if (orderCode != null) {
            redisTemplate.delete("order:timeout:" + orderCode);
            redisTemplate.delete("order:idempotent:" + orderCode);
        }
    }
}
