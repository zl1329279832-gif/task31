package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.OrderDAO;
import com.ozm.tmall.entity.dao.OrderItemDiscountDAO;
import com.ozm.tmall.entity.pojo.Order;
import com.ozm.tmall.entity.pojo.OrderItem;
import com.ozm.tmall.entity.pojo.OrderItemDiscount;
import com.ozm.tmall.entity.pojo.User;
import com.ozm.tmall.entity.pojo.UserCoupon;
import com.ozm.tmall.util.Page4Navigator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheConfig;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.PostConstruct;
import java.util.*;
import java.util.concurrent.TimeUnit;

@Service
@CacheConfig(cacheNames = "orders")
public class OrderService {

    public static final String waitPay = "waitPay";
    public static final String waitDelivery = "waitDelivery";
    public static final String waitConfirm = "waitConfirm";
    public static final String waitReview = "waitReview";
    public static final String finish = "finish";
    public static final String delete = "delete";
    public static final String cancelled = "cancelled";

    @Autowired
    OrderDAO orderDAO;
    @Autowired
    OrderItemService orderItemService;
    @Autowired
    InventoryService inventoryService;
    @Autowired
    PromotionService promotionService;
    @Autowired
    CouponService couponService;
    @Autowired
    PurchaseLimitService purchaseLimitService;
    @Autowired
    OrderItemDiscountDAO orderItemDiscountDAO;
    @Autowired
    RedisTemplate<String, Object> redisTemplate;

    private DefaultRedisScript<Long> idempotentScript;

    @PostConstruct
    public void initScripts() {
        idempotentScript = new DefaultRedisScript<>();
        idempotentScript.setLocation(new ClassPathResource("lua/idempotent_check.lua"));
        idempotentScript.setResultType(Long.class);
    }

    @Cacheable(key="'orders-page-'+#p0+ '-' + #p1")
    public Page4Navigator<Order> list(int start, int size, int navigatePages) {
        Sort sort = new Sort(Sort.Direction.DESC, "id");
        Pageable pageable = new PageRequest(start, size, sort);
        Page pageFromJpa = orderDAO.findAll(pageable);
        return new Page4Navigator<>(pageFromJpa, navigatePages);
    }

    public void removeOrderFromOrderItem(List<Order> orders) {
        for (Order order : orders)
            removeOrderFromOrderItem(order);
    }

    public void removeOrderFromOrderItem(Order order) {
        List<OrderItem> orderItems = order.getOrderItems();
        if (orderItems != null) {
            for (OrderItem orderItem : orderItems) {
                orderItem.setOrder(null);
            }
        }
    }

    @Cacheable(key="'orders-one-'+ #p0")
    public Order get(int id) {
        return orderDAO.findOne(id);
    }

    @CacheEvict(allEntries = true)
    public void update(Order bean) {
        orderDAO.save(bean);
    }

    /**
     * @deprecated 保留向后兼容, 新流程使用 createOrderWithSettlement
     */
    @Deprecated
    @CacheEvict(allEntries = true)
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public float add(Order order, List<OrderItem> ois) {
        float total = 0;
        add(order);
        for (OrderItem oi : ois) {
            oi.setOrder(order);
            orderItemService.update(oi);
            total += oi.getProduct().getPromotePrice() * oi.getNumber();
        }
        return total;
    }

    @CacheEvict(allEntries = true)
    public void add(Order order) {
        orderDAO.save(order);
    }

    @Cacheable(key="'orders-uid-'+ #p0.id")
    public List<Order> listByUserWithoutDelete(User user) {
        List<Order> orders = listByUserAndNotDeleted(user);
        orderItemService.fill(orders);
        return orders;
    }

    @Cacheable(key="'orders-uid-'+ #p0.id")
    public List<Order> listByUserAndNotDeleted(User user) {
        return orderDAO.findByUserAndStatusNotOrderByIdDesc(user, OrderService.delete);
    }

    public void cacl(Order o) {
        List<OrderItem> orderItems = o.getOrderItems();
        float total = 0;
        for (OrderItem orderItem : orderItems) {
            total += orderItem.getProduct().getPromotePrice() * orderItem.getNumber();
        }
        o.setTotal(total);
    }

    // ========== 新增: 组合促销结算核心方法 ==========

    /**
     * 创建订单并执行完整结算: 限购检查 → 库存预占 → 促销计算 → 持久化 → 锁定优惠券 → 设置超时
     */
    @CacheEvict(allEntries = true)
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public SettlementResult createOrderWithSettlement(
            Order order,
            List<OrderItem> ois,
            List<UserCoupon> selectedCoupons) {

        // 1. 限购检查
        for (OrderItem oi : ois) {
            if (!purchaseLimitService.checkLimit(order.getUser(), oi.getProduct(), oi.getNumber())) {
                throw new RuntimeException("商品 [" + oi.getProduct().getName() + "] 超出限购数量");
            }
        }

        // 2. 库存预占 (all-or-nothing)
        Map<Integer, Integer> stockMap = new LinkedHashMap<>();
        for (OrderItem oi : ois) {
            stockMap.merge(oi.getProduct().getId(), oi.getNumber(), Integer::sum);
        }
        if (!inventoryService.batchReserveStock(stockMap)) {
            throw new RuntimeException("库存不足");
        }

        try {
            // 3. 计算促销
            PromotionContext ctx = promotionService.calculatePromotions(ois, order.getUser(), selectedCoupons);

            // 4. 持久化订单
            add(order);

            // 5. 持久化订单项 + 优惠明细
            float totalOriginal = 0;
            float totalDiscount = 0;
            for (OrderItem oi : ois) {
                oi.setOrder(order);
                float original = oi.getProduct().getPromotePrice() * oi.getNumber();
                oi.setOriginalSubtotal(original);
                oi.setReservedStock(oi.getNumber());

                float itemDiscount = ctx.getTotalDiscountForItem(oi.getId());
                oi.setTotalDiscount(itemDiscount);
                oi.setActualPayment(Math.max(0.01f, original - itemDiscount));

                orderItemService.update(oi);
                totalOriginal += original;
                totalDiscount += itemDiscount;

                // 保存优惠明细
                for (OrderItemDiscount oid : ctx.getDiscountsForItem(oi.getId())) {
                    oid.setOrderItem(oi);
                    orderItemDiscountDAO.save(oid);
                }
            }

            float actualPayment = totalOriginal - totalDiscount;
            order.setTotal(totalOriginal);
            order.setTotalDiscount(totalDiscount);
            order.setActualPayment(actualPayment);
            update(order);

            // 6. 锁定优惠券
            if (selectedCoupons != null && !selectedCoupons.isEmpty()) {
                couponService.lockCoupons(selectedCoupons, order.getOrderCode());
            }

            // 7. 设置 Redis 超时 key (30分钟 TTL)
            redisTemplate.opsForValue().set(
                    "order:timeout:" + order.getOrderCode(),
                    String.valueOf(order.getId()),
                    30, TimeUnit.MINUTES
            );

            return new SettlementResult(order.getId(), totalOriginal, totalDiscount, actualPayment);

        } catch (Exception e) {
            // 异常时回滚库存
            for (Map.Entry<Integer, Integer> entry : stockMap.entrySet()) {
                inventoryService.releaseStock(entry.getKey(), entry.getValue());
            }
            throw e;
        }
    }

    /**
     * 取消订单: 释放库存 + 释放优惠券 + 删除优惠明细 + 状态改 cancelled
     */
    @CacheEvict(allEntries = true)
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public void cancelOrder(int orderId) {
        Order order = get(orderId);
        if (order == null) {
            throw new RuntimeException("订单不存在");
        }
        if (!OrderService.waitPay.equals(order.getStatus())) {
            throw new RuntimeException("只能取消待支付订单");
        }

        List<OrderItem> ois = orderItemService.listByOrder(order);
        for (OrderItem oi : ois) {
            // 释放库存
            if (oi.getReservedStock() > 0) {
                inventoryService.releaseStock(oi.getProduct().getId(), oi.getReservedStock());
                oi.setReservedStock(0);
                orderItemService.update(oi);
            }
            // 删除优惠明细
            orderItemDiscountDAO.deleteByOrderItem(oi);
        }

        // 释放优惠券
        couponService.releaseCoupons(order.getOrderCode());

        // 更新状态
        order.setStatus(cancelled);
        update(order);

        // 删除超时 key
        redisTemplate.delete("order:timeout:" + order.getOrderCode());
    }

    /**
     * 幂等支付回调。
     * @return true = 首次处理成功, false = 重复调用(已处理过)
     */
    @CacheEvict(allEntries = true)
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public boolean processPayment(int orderId) {
        Order order = get(orderId);
        if (order == null) {
            throw new RuntimeException("订单不存在");
        }

        // Redis 幂等检查
        String key = "order:idempotent:" + order.getOrderCode();
        Long result = redisTemplate.execute(
                idempotentScript,
                Collections.singletonList(key)
        );
        if (result == null || result == 0L) {
            return false; // 已处理过
        }

        // 更新订单状态
        order.setStatus(OrderService.waitDelivery);
        order.setPayDate(new Date());
        order.setPaymentIdempotentKey(UUID.randomUUID().toString());
        update(order);

        // 确认库存扣减
        List<OrderItem> ois = orderItemService.listByOrder(order);
        for (OrderItem oi : ois) {
            inventoryService.confirmStock(oi.getProduct().getId(), oi.getNumber());
        }

        // 消费优惠券
        couponService.consumeCoupons(order.getOrderCode());

        // 删除超时 key
        redisTemplate.delete("order:timeout:" + order.getOrderCode());

        return true;
    }
}
