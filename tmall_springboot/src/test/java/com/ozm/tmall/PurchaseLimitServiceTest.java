package com.ozm.tmall;

import com.ozm.tmall.entity.pojo.*;
import com.ozm.tmall.entity.service.OrderService;
import org.junit.Test;

import java.util.Date;

import static org.junit.Assert.*;

public class PurchaseLimitServiceTest extends BaseTest {

    @Test
    public void testWithinLimit() {
        Category cat = createCategory("限购内分类");
        Product p = createProduct(cat, "限购内商品", 100f, 100);
        User user = createUser("limitUser1");

        // 设置限购: 每人最多10件
        PurchaseLimit limit = new PurchaseLimit();
        limit.setProduct(p);
        limit.setMaxQuantity(10);
        limit.setEnabled(true);
        purchaseLimitDAO.save(limit);

        // 用户未购买过, 买5件应该允许
        assertTrue(purchaseLimitService.checkLimit(user, p, 5));
    }

    @Test
    public void testExceedsLimit() {
        Category cat = createCategory("超限分类");
        Product p = createProduct(cat, "超限商品", 100f, 100);
        User user = createUser("limitUser2");

        // 设置限购: 每人最多5件
        PurchaseLimit limit = new PurchaseLimit();
        limit.setProduct(p);
        limit.setMaxQuantity(5);
        limit.setEnabled(true);
        purchaseLimitDAO.save(limit);

        // 模拟用户已购买5件 (创建一个已支付的订单)
        Order order = new Order();
        order.setOrderCode("LIMIT_EXIST_" + System.currentTimeMillis());
        order.setCreateDate(new Date());
        order.setUser(user);
        order.setStatus(OrderService.waitDelivery);
        order.setPayDate(new Date());
        orderDAO.save(order);

        OrderItem oi = new OrderItem();
        oi.setUser(user);
        oi.setProduct(p);
        oi.setNumber(5);
        oi.setOrder(order);
        orderItemDAO.save(oi);

        // 再买1件应该被拒绝
        assertFalse(purchaseLimitService.checkLimit(user, p, 1));
    }

    @Test
    public void testNoLimitConfigured() {
        Category cat = createCategory("无限购分类");
        Product p = createProduct(cat, "无限购商品", 100f, 100);
        User user = createUser("limitUser3");

        // 没有配置限购规则, 应该允许任意数量
        assertTrue(purchaseLimitService.checkLimit(user, p, 100));
    }
}
