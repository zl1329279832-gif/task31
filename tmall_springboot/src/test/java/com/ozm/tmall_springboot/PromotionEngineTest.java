package com.ozm.tmall_springboot;

import com.ozm.tmall.entity.pojo.*;
import com.ozm.tmall.entity.service.PromotionEngine;
import com.ozm.tmall.entity.service.PromotionResult;
import com.ozm.tmall.entity.service.PromotionService;
import com.ozm.tmall.entity.dao.PromotionCategoryDAO;
import com.ozm.tmall.entity.dao.PromotionProductDAO;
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
public class PromotionEngineTest {

    @InjectMocks
    PromotionEngine promotionEngine;

    @Mock
    PromotionService promotionService;

    @Mock
    PromotionProductDAO promotionProductDAO;

    @Mock
    PromotionCategoryDAO promotionCategoryDAO;

    private Category category;
    private Product productA;
    private Product productB;
    private User user;

    @Before
    public void setUp() {
        category = new Category();
        category.setId(1);
        category.setName("手机");

        productA = new Product();
        productA.setId(1);
        productA.setName("商品A");
        productA.setPromotePrice(100f);
        productA.setCategory(category);

        productB = new Product();
        productB.setId(2);
        productB.setName("商品B");
        productB.setPromotePrice(200f);
        productB.setCategory(category);

        user = new User();
        user.setId(1);
        user.setName("testuser");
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
    public void testNoActivePromotion() {
        when(promotionService.listActive()).thenReturn(Collections.emptyList());

        List<OrderItem> items = Arrays.asList(
                createOrderItem(1, productA, 2)
        );
        PromotionResult result = promotionEngine.calculate(items, user);

        assertEquals(200f, result.getOriginalTotal(), 0.01f);
        assertEquals(0f, result.getDiscountTotal(), 0.01f);
        assertEquals(200f, result.getPayAmount(), 0.01f);
        assertTrue(result.getDetails().isEmpty());
    }

    @Test
    public void testSingleMemberDiscount() {
        Promotion promo = createPromotion(1, PromotionEngine.MEMBER_DISCOUNT, "会员9折", 1);
        promo.setDiscountRate(0.9f);

        when(promotionService.listActive()).thenReturn(Arrays.asList(promo));
        PromotionProduct pp = new PromotionProduct();
        pp.setPromotion(promo);
        pp.setProduct(productA);
        when(promotionProductDAO.findByPromotion(promo)).thenReturn(Arrays.asList(pp));
        when(promotionCategoryDAO.findByPromotion(promo)).thenReturn(Collections.emptyList());

        List<OrderItem> items = Arrays.asList(createOrderItem(1, productA, 2));
        PromotionResult result = promotionEngine.calculate(items, user);

        assertEquals(200f, result.getOriginalTotal(), 0.01f);
        assertEquals(20f, result.getDiscountTotal(), 0.01f);
        assertEquals(180f, result.getPayAmount(), 0.01f);
    }

    @Test
    public void testSingleTimeDiscount() {
        Promotion promo = createPromotion(1, PromotionEngine.TIME_DISCOUNT, "限时8折", 2);
        promo.setDiscountRate(0.8f);

        when(promotionService.listActive()).thenReturn(Arrays.asList(promo));
        PromotionProduct pp = new PromotionProduct();
        pp.setPromotion(promo);
        pp.setProduct(productA);
        when(promotionProductDAO.findByPromotion(promo)).thenReturn(Arrays.asList(pp));
        when(promotionCategoryDAO.findByPromotion(promo)).thenReturn(Collections.emptyList());

        List<OrderItem> items = Arrays.asList(createOrderItem(1, productA, 1));
        PromotionResult result = promotionEngine.calculate(items, user);

        assertEquals(100f, result.getOriginalTotal(), 0.01f);
        assertEquals(20f, result.getDiscountTotal(), 0.01f);
        assertEquals(80f, result.getPayAmount(), 0.01f);
    }

    @Test
    public void testProductCoupon() {
        Promotion promo = createPromotion(1, PromotionEngine.PRODUCT_COUPON, "单品券10元", 3);
        promo.setCouponAmount(10f);

        when(promotionService.listActive()).thenReturn(Arrays.asList(promo));
        PromotionProduct pp = new PromotionProduct();
        pp.setPromotion(promo);
        pp.setProduct(productA);
        when(promotionProductDAO.findByPromotion(promo)).thenReturn(Arrays.asList(pp));
        when(promotionCategoryDAO.findByPromotion(promo)).thenReturn(Collections.emptyList());

        List<OrderItem> items = Arrays.asList(createOrderItem(1, productA, 2));
        PromotionResult result = promotionEngine.calculate(items, user);

        assertEquals(200f, result.getOriginalTotal(), 0.01f);
        assertEquals(20f, result.getDiscountTotal(), 0.01f);
        assertEquals(180f, result.getPayAmount(), 0.01f);
    }

    @Test
    public void testCategoryCoupon() {
        Promotion promo = createPromotion(1, PromotionEngine.CATEGORY_COUPON, "分类券30元", 4);
        promo.setCouponAmount(30f);

        when(promotionService.listActive()).thenReturn(Arrays.asList(promo));
        when(promotionProductDAO.findByPromotion(promo)).thenReturn(Collections.emptyList());
        PromotionCategory pc = new PromotionCategory();
        pc.setPromotion(promo);
        pc.setCategory(category);
        when(promotionCategoryDAO.findByPromotion(promo)).thenReturn(Arrays.asList(pc));

        List<OrderItem> items = Arrays.asList(
                createOrderItem(1, productA, 1),
                createOrderItem(2, productB, 1)
        );
        PromotionResult result = promotionEngine.calculate(items, user);

        assertEquals(300f, result.getOriginalTotal(), 0.01f);
        assertEquals(30f, result.getDiscountTotal(), 0.01f);
        assertEquals(270f, result.getPayAmount(), 0.01f);
    }

    @Test
    public void testFullReduce() {
        Promotion promo = createPromotion(1, PromotionEngine.FULL_REDUCE, "满200减50", 5);
        promo.setThresholdAmount(200f);
        promo.setReduceAmount(50f);

        when(promotionService.listActive()).thenReturn(Arrays.asList(promo));
        when(promotionProductDAO.findByPromotion(promo)).thenReturn(Collections.emptyList());
        when(promotionCategoryDAO.findByPromotion(promo)).thenReturn(Collections.emptyList());

        List<OrderItem> items = Arrays.asList(
                createOrderItem(1, productA, 1),
                createOrderItem(2, productB, 1)
        );
        PromotionResult result = promotionEngine.calculate(items, user);

        assertEquals(300f, result.getOriginalTotal(), 0.01f);
        assertEquals(50f, result.getDiscountTotal(), 0.01f);
        assertEquals(250f, result.getPayAmount(), 0.01f);
    }

    @Test
    public void testFullReduceNotMeetThreshold() {
        Promotion promo = createPromotion(1, PromotionEngine.FULL_REDUCE, "满500减100", 5);
        promo.setThresholdAmount(500f);
        promo.setReduceAmount(100f);

        when(promotionService.listActive()).thenReturn(Arrays.asList(promo));
        when(promotionProductDAO.findByPromotion(promo)).thenReturn(Collections.emptyList());
        when(promotionCategoryDAO.findByPromotion(promo)).thenReturn(Collections.emptyList());

        List<OrderItem> items = Arrays.asList(createOrderItem(1, productA, 1));
        PromotionResult result = promotionEngine.calculate(items, user);

        assertEquals(100f, result.getOriginalTotal(), 0.01f);
        assertEquals(0f, result.getDiscountTotal(), 0.01f);
        assertEquals(100f, result.getPayAmount(), 0.01f);
    }

    @Test
    public void testCombinedPromotions() {
        // 会员9折 + 满200减30
        Promotion memberPromo = createPromotion(1, PromotionEngine.MEMBER_DISCOUNT, "会员9折", 1);
        memberPromo.setDiscountRate(0.9f);

        Promotion fullReduce = createPromotion(2, PromotionEngine.FULL_REDUCE, "满200减30", 5);
        fullReduce.setThresholdAmount(200f);
        fullReduce.setReduceAmount(30f);

        when(promotionService.listActive()).thenReturn(Arrays.asList(memberPromo, fullReduce));

        PromotionProduct pp = new PromotionProduct();
        pp.setPromotion(memberPromo);
        pp.setProduct(productA);
        when(promotionProductDAO.findByPromotion(memberPromo)).thenReturn(Arrays.asList(pp));
        when(promotionCategoryDAO.findByPromotion(memberPromo)).thenReturn(Collections.emptyList());
        when(promotionProductDAO.findByPromotion(fullReduce)).thenReturn(Collections.emptyList());
        when(promotionCategoryDAO.findByPromotion(fullReduce)).thenReturn(Collections.emptyList());

        // 商品A 100*3=300, 会员折扣后 270, 满200减30后 240
        List<OrderItem> items = Arrays.asList(createOrderItem(1, productA, 3));
        PromotionResult result = promotionEngine.calculate(items, user);

        assertEquals(300f, result.getOriginalTotal(), 0.01f);
        assertEquals(60f, result.getDiscountTotal(), 0.01f);
        assertEquals(240f, result.getPayAmount(), 0.01f);
        assertEquals(2, result.getDetails().size());
    }

    @Test
    public void testDiscountNotBelowZero() {
        // 券面额大于商品价
        Promotion promo = createPromotion(1, PromotionEngine.PRODUCT_COUPON, "单品券200元", 3);
        promo.setCouponAmount(200f);

        when(promotionService.listActive()).thenReturn(Arrays.asList(promo));
        PromotionProduct pp = new PromotionProduct();
        pp.setPromotion(promo);
        pp.setProduct(productA);
        when(promotionProductDAO.findByPromotion(promo)).thenReturn(Arrays.asList(pp));
        when(promotionCategoryDAO.findByPromotion(promo)).thenReturn(Collections.emptyList());

        List<OrderItem> items = Arrays.asList(createOrderItem(1, productA, 1));
        PromotionResult result = promotionEngine.calculate(items, user);

        // 优惠不超过商品价
        assertTrue(result.getPayAmount() >= 0);
        assertTrue(result.getDiscountTotal() <= result.getOriginalTotal());
    }

    @Test
    public void testDiscountSplitAccuracy() {
        // 满减拆分到多个商品，验证总分摊=总优惠
        Promotion promo = createPromotion(1, PromotionEngine.FULL_REDUCE, "满100减33", 5);
        promo.setThresholdAmount(100f);
        promo.setReduceAmount(33f);

        when(promotionService.listActive()).thenReturn(Arrays.asList(promo));
        when(promotionProductDAO.findByPromotion(promo)).thenReturn(Collections.emptyList());
        when(promotionCategoryDAO.findByPromotion(promo)).thenReturn(Collections.emptyList());

        List<OrderItem> items = Arrays.asList(
                createOrderItem(1, productA, 1),
                createOrderItem(2, productB, 1)
        );
        PromotionResult result = promotionEngine.calculate(items, user);

        float totalItemDiscount = 0;
        for (float discount : result.getItemDiscountMap().values()) {
            totalItemDiscount += discount;
        }
        assertEquals(result.getDiscountTotal(), totalItemDiscount, 0.01f);
    }
}
