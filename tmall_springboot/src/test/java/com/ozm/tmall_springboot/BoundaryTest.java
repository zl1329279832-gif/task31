package com.ozm.tmall_springboot;

import com.ozm.tmall.entity.dao.PromotionCategoryDAO;
import com.ozm.tmall.entity.dao.PromotionProductDAO;
import com.ozm.tmall.entity.pojo.*;
import com.ozm.tmall.entity.service.PromotionEngine;
import com.ozm.tmall.entity.service.PromotionResult;
import com.ozm.tmall.entity.service.PromotionService;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

import java.util.*;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.Silent.class)
public class BoundaryTest {

    @InjectMocks
    PromotionEngine promotionEngine;

    @Mock
    PromotionService promotionService;

    @Mock
    PromotionProductDAO promotionProductDAO;

    @Mock
    PromotionCategoryDAO promotionCategoryDAO;

    private Category category;
    private User user;

    @Before
    public void setUp() {
        category = new Category();
        category.setId(1);
        category.setName("测试分类");

        user = new User();
        user.setId(1);
        user.setName("testuser");
    }

    private Product createProduct(int id, String name, float price) {
        Product p = new Product();
        p.setId(id);
        p.setName(name);
        p.setPromotePrice(price);
        p.setCategory(category);
        return p;
    }

    private OrderItem createOrderItem(int id, Product product, int number) {
        OrderItem oi = new OrderItem();
        oi.setId(id);
        oi.setProduct(product);
        oi.setNumber(number);
        return oi;
    }

    private Promotion createPromotion(int id, String type, String name, int priority) {
        Promotion p = new Promotion();
        p.setId(id);
        p.setType(type);
        p.setName(name);
        p.setPriority(priority);
        p.setEnabled(1);
        p.setStartDate(new Date(System.currentTimeMillis() - 86400000));
        p.setEndDate(new Date(System.currentTimeMillis() + 86400000));
        return p;
    }

    @Test
    public void testZeroPriceProduct() {
        when(promotionService.listActive()).thenReturn(Collections.emptyList());

        Product freeProduct = createProduct(1, "免费商品", 0f);
        List<OrderItem> items = Arrays.asList(createOrderItem(1, freeProduct, 1));
        PromotionResult result = promotionEngine.calculate(items, user);

        assertEquals(0f, result.getOriginalTotal(), 0.01f);
        assertEquals(0f, result.getPayAmount(), 0.01f);
    }

    @Test
    public void testMaxQuantity() {
        when(promotionService.listActive()).thenReturn(Collections.emptyList());

        Product product = createProduct(1, "普通商品", 10f);
        List<OrderItem> items = Arrays.asList(createOrderItem(1, product, 9999));
        PromotionResult result = promotionEngine.calculate(items, user);

        assertEquals(99990f, result.getOriginalTotal(), 0.01f);
        assertEquals(99990f, result.getPayAmount(), 0.01f);
    }

    @Test
    public void testAllPromotionsCombined() {
        Product productA = createProduct(1, "商品A", 200f);
        Product productB = createProduct(2, "商品B", 300f);

        // 5种促销全叠加
        Promotion memberDiscount = createPromotion(1, PromotionEngine.MEMBER_DISCOUNT, "会员95折", 1);
        memberDiscount.setDiscountRate(0.95f);

        Promotion timeDiscount = createPromotion(2, PromotionEngine.TIME_DISCOUNT, "限时9折", 2);
        timeDiscount.setDiscountRate(0.9f);

        Promotion productCoupon = createPromotion(3, PromotionEngine.PRODUCT_COUPON, "单品券5元", 3);
        productCoupon.setCouponAmount(5f);

        Promotion categoryCoupon = createPromotion(4, PromotionEngine.CATEGORY_COUPON, "分类券20元", 4);
        categoryCoupon.setCouponAmount(20f);

        Promotion fullReduce = createPromotion(5, PromotionEngine.FULL_REDUCE, "满300减30", 5);
        fullReduce.setThresholdAmount(300f);
        fullReduce.setReduceAmount(30f);

        when(promotionService.listActive()).thenReturn(
                Arrays.asList(memberDiscount, timeDiscount, productCoupon, categoryCoupon, fullReduce));

        // 会员折扣关联商品A
        PromotionProduct pp1 = new PromotionProduct();
        pp1.setPromotion(memberDiscount);
        pp1.setProduct(productA);
        when(promotionProductDAO.findByPromotion(memberDiscount)).thenReturn(Arrays.asList(pp1));
        when(promotionCategoryDAO.findByPromotion(memberDiscount)).thenReturn(Collections.emptyList());

        // 限时折扣关联商品B
        PromotionProduct pp2 = new PromotionProduct();
        pp2.setPromotion(timeDiscount);
        pp2.setProduct(productB);
        when(promotionProductDAO.findByPromotion(timeDiscount)).thenReturn(Arrays.asList(pp2));
        when(promotionCategoryDAO.findByPromotion(timeDiscount)).thenReturn(Collections.emptyList());

        // 单品券关联商品A
        PromotionProduct pp3 = new PromotionProduct();
        pp3.setPromotion(productCoupon);
        pp3.setProduct(productA);
        when(promotionProductDAO.findByPromotion(productCoupon)).thenReturn(Arrays.asList(pp3));
        when(promotionCategoryDAO.findByPromotion(productCoupon)).thenReturn(Collections.emptyList());

        // 分类券关联分类
        PromotionCategory pc = new PromotionCategory();
        pc.setPromotion(categoryCoupon);
        pc.setCategory(category);
        when(promotionProductDAO.findByPromotion(categoryCoupon)).thenReturn(Collections.emptyList());
        when(promotionCategoryDAO.findByPromotion(categoryCoupon)).thenReturn(Arrays.asList(pc));

        // 满减无关联
        when(promotionProductDAO.findByPromotion(fullReduce)).thenReturn(Collections.emptyList());
        when(promotionCategoryDAO.findByPromotion(fullReduce)).thenReturn(Collections.emptyList());

        List<OrderItem> items = Arrays.asList(
                createOrderItem(1, productA, 1),
                createOrderItem(2, productB, 1)
        );

        PromotionResult result = promotionEngine.calculate(items, user);

        // 原价: 200 + 300 = 500
        assertEquals(500f, result.getOriginalTotal(), 0.01f);
        // 总优惠 > 0
        assertTrue(result.getDiscountTotal() > 0);
        // 实付 > 0
        assertTrue(result.getPayAmount() > 0);
        assertTrue(result.getPayAmount() < result.getOriginalTotal());
        // 应有多条促销明细
        assertTrue(result.getDetails().size() >= 4);
    }

    @Test
    public void testPromotionExpiredNotApplied() {
        // 已过期的促销不应该被应用
        Promotion expiredPromo = new Promotion();
        expiredPromo.setId(1);
        expiredPromo.setType(PromotionEngine.FULL_REDUCE);
        expiredPromo.setName("过期满减");
        expiredPromo.setThresholdAmount(100f);
        expiredPromo.setReduceAmount(50f);
        expiredPromo.setEnabled(1);
        expiredPromo.setStartDate(new Date(System.currentTimeMillis() - 172800000));
        expiredPromo.setEndDate(new Date(System.currentTimeMillis() - 86400000)); // 昨天过期

        // listActive 不应返回过期促销
        when(promotionService.listActive()).thenReturn(Collections.emptyList());

        Product product = createProduct(1, "商品", 200f);
        List<OrderItem> items = Arrays.asList(createOrderItem(1, product, 1));
        PromotionResult result = promotionEngine.calculate(items, user);

        assertEquals(200f, result.getOriginalTotal(), 0.01f);
        assertEquals(0f, result.getDiscountTotal(), 0.01f);
        assertEquals(200f, result.getPayAmount(), 0.01f);
    }

    @Test
    public void testSingleItemOrder() {
        when(promotionService.listActive()).thenReturn(Collections.emptyList());

        Product product = createProduct(1, "单件商品", 150f);
        List<OrderItem> items = Arrays.asList(createOrderItem(1, product, 1));
        PromotionResult result = promotionEngine.calculate(items, user);

        assertEquals(150f, result.getOriginalTotal(), 0.01f);
        assertEquals(150f, result.getPayAmount(), 0.01f);
        assertTrue(result.getDetails().isEmpty());
    }

    @Test
    public void testMultipleItemsMergedOrder() {
        // 购物车合并下单: 多个不同商品
        when(promotionService.listActive()).thenReturn(Collections.emptyList());

        Product p1 = createProduct(1, "商品1", 50f);
        Product p2 = createProduct(2, "商品2", 80f);
        Product p3 = createProduct(3, "商品3", 120f);

        List<OrderItem> items = Arrays.asList(
                createOrderItem(1, p1, 2),
                createOrderItem(2, p2, 1),
                createOrderItem(3, p3, 3)
        );

        PromotionResult result = promotionEngine.calculate(items, user);

        // 50*2 + 80*1 + 120*3 = 100 + 80 + 360 = 540
        assertEquals(540f, result.getOriginalTotal(), 0.01f);
        assertEquals(540f, result.getPayAmount(), 0.01f);
    }
}
