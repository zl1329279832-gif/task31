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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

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

    private static final long ORDER_LOCK_TTL_MS = 10000;
    private static final int ORDER_LOCK_MAX_RETRIES = 20;
    private static final long ORDER_LOCK_RETRY_INTERVAL_MS = 50;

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
    @Autowired
    ProductService productService;
    @Autowired
    PlatformTransactionManager transactionManager;

    private DefaultRedisScript<Long> idempotentScript;
    private DefaultRedisScript<Long> acquireLockScript;
    private DefaultRedisScript<Long> releaseLockScript;

    @PostConstruct
    public void initScripts() {
        idempotentScript = new DefaultRedisScript<>();
        idempotentScript.setLocation(new ClassPathResource("lua/idempotent_check.lua"));
        idempotentScript.setResultType(Long.class);

        acquireLockScript = new DefaultRedisScript<>();
        acquireLockScript.setLocation(new ClassPathResource("lua/acquire_lock.lua"));
        acquireLockScript.setResultType(Long.class);

        releaseLockScript = new DefaultRedisScript<>();
        releaseLockScript.setLocation(new ClassPathResource("lua/release_lock.lua"));
        releaseLockScript.setResultType(Long.class);
    }

    // ========== 分布式锁 ==========

    /**
     * 尝试获取订单级分布式锁。
     * @return 锁 token(释放时需要), null 表示获取失败
     */
    private String tryAcquireOrderLock(String orderCode, long ttlMillis) {
        String token = UUID.randomUUID().toString();
        String key = "order:lock:" + orderCode;
        Long result = redisTemplate.execute(
                acquireLockScript,
                Collections.singletonList(key),
                token, ttlMillis
        );
        return (result != null && result == 1L) ? token : null;
    }

    private void releaseOrderLock(String orderCode, String token) {
        if (token == null) return;
        String key = "order:lock:" + orderCode;
        redisTemplate.execute(
                releaseLockScript,
                Collections.singletonList(key),
                token
        );
    }

    /**
     * 带重试的锁获取，获取失败抛异常。
     */
    private String acquireOrderLockWithRetry(String orderCode) {
        for (int i = 0; i < ORDER_LOCK_MAX_RETRIES; i++) {
            String token = tryAcquireOrderLock(orderCode, ORDER_LOCK_TTL_MS);
            if (token != null) return token;
            try {
                Thread.sleep(ORDER_LOCK_RETRY_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        throw new RuntimeException("无法获取订单锁, 请稍后重试");
    }

    // ========== 基础 CRUD ==========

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

    // ========== 组合促销结算核心方法 ==========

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

    // ========== 取消订单 (分布式锁保护) ==========

    /**
     * 取消订单: 获取分布式锁 → 事务内释放库存 + 优惠券 → 设置状态。
     * 幂等: 已取消的订单重复调用直接返回; 已支付的订单拒绝取消。
     */
    @CacheEvict(allEntries = true)
    public void cancelOrder(int orderId) {
        // 预读订单获取 orderCode (用于锁键)
        Order preRead = orderDAO.findOne(orderId);
        if (preRead == null) {
            throw new RuntimeException("订单不存在");
        }
        String orderCode = preRead.getOrderCode();

        String lockToken = acquireOrderLockWithRetry(orderCode);
        try {
            // 在锁保护下执行事务, 确保 DB 读取到最新已提交数据
            new TransactionTemplate(transactionManager).execute(status -> {
                doCancelOrderInTx(orderId, orderCode);
                return null;
            });
        } finally {
            releaseOrderLock(orderCode, lockToken);
        }
    }

    private void doCancelOrderInTx(int orderId, String orderCode) {
        Order order = orderDAO.findOne(orderId);
        if (order == null) {
            throw new RuntimeException("订单不存在");
        }

        // 幂等: 已取消则静默返回
        if (cancelled.equals(order.getStatus())) {
            return;
        }

        // 已支付(或其他非 waitPay 状态) → 拒绝取消
        if (!waitPay.equals(order.getStatus())) {
            throw new RuntimeException("只能取消待支付订单, 当前状态: " + order.getStatus());
        }

        // 二次检查: 如果幂等键已存在, 说明支付回调已成功处理(事务已提交但状态还没被我们读到的极端情况)
        Boolean paidAlready = redisTemplate.hasKey("order:idempotent:" + orderCode);
        if (Boolean.TRUE.equals(paidAlready)) {
            throw new RuntimeException("订单已支付, 无法取消");
        }

        // ---- 开始取消流程 ----

        List<OrderItem> ois = orderItemService.listByOrder(order);
        for (OrderItem oi : ois) {
            // 释放预占库存 (仅当 reservedStock > 0, 防止重复释放)
            if (oi.getReservedStock() > 0) {
                inventoryService.releaseStock(oi.getProduct().getId(), oi.getReservedStock());
                oi.setReservedStock(0);
                orderItemService.update(oi);
            }
            // 删除优惠明细
            orderItemDiscountDAO.deleteByOrderItem(oi);
        }

        // 释放优惠券
        couponService.releaseCoupons(orderCode);

        // 更新状态
        order.setStatus(cancelled);
        orderDAO.save(order);

        // 删除超时 key
        redisTemplate.delete("order:timeout:" + orderCode);
    }

    // ========== 支付回调 (分布式锁 + 幂等) ==========

    /**
     * 幂等支付回调。
     * 流程: 快速幂等拒绝 → 分布式锁 → 事务(状态校验 + 确认库存 + 消费优惠券) → 设置幂等键 → ES 同步
     * @return true = 首次处理成功, false = 重复调用或已取消
     */
    @CacheEvict(allEntries = true)
    public boolean processPayment(int orderId) {
        // 预读订单获取 orderCode
        Order preRead = orderDAO.findOne(orderId);
        if (preRead == null) {
            throw new RuntimeException("订单不存在");
        }
        String orderCode = preRead.getOrderCode();

        // 快速路径: 幂等键已存在 → 已处理过, 无需获取锁
        if (Boolean.TRUE.equals(redisTemplate.hasKey("order:idempotent:" + orderCode))) {
            return false;
        }

        String lockToken = acquireOrderLockWithRetry(orderCode);
        try {
            // 收集需要同步 ES 的商品 ID
            List<Integer> productIdsToSync = new ArrayList<>();

            Boolean result = new TransactionTemplate(transactionManager).execute(status -> {
                return doProcessPaymentInTx(orderId, orderCode, productIdsToSync);
            });

            boolean success = Boolean.TRUE.equals(result);
            if (success) {
                // 事务提交成功后设置幂等键 (24小时过期)
                redisTemplate.opsForValue().set(
                        "order:idempotent:" + orderCode, "1",
                        86400, TimeUnit.SECONDS
                );
                // 同步 ES 价格/库存缓存
                for (Integer pid : productIdsToSync) {
                    try {
                        productService.syncSingleProductToES(pid);
                    } catch (Exception e) {
                        // ES 同步失败不影响支付流程, 记录日志
                    }
                }
            }
            return success;

        } finally {
            releaseOrderLock(orderCode, lockToken);
        }
    }

    private boolean doProcessPaymentInTx(int orderId, String orderCode,
                                         List<Integer> productIdsToSync) {
        Order order = orderDAO.findOne(orderId);
        if (order == null) {
            throw new RuntimeException("订单不存在");
        }

        // 状态校验: 非 waitPay 说明已取消或已处理
        if (!waitPay.equals(order.getStatus())) {
            return false;
        }

        // 更新订单状态
        order.setStatus(waitDelivery);
        order.setPayDate(new Date());
        order.setPaymentIdempotentKey(UUID.randomUUID().toString());
        orderDAO.save(order);

        // 确认库存扣减 (预占 → 正式扣减)
        List<OrderItem> ois = orderItemService.listByOrder(order);
        for (OrderItem oi : ois) {
            inventoryService.confirmStock(oi.getProduct().getId(), oi.getNumber());
            // 标记预占已消费
            oi.setReservedStock(0);
            orderItemService.update(oi);
            // 记录需要同步的商品
            productIdsToSync.add(oi.getProduct().getId());
        }

        // 消费优惠券
        couponService.consumeCoupons(orderCode);

        // 删除超时 key
        redisTemplate.delete("order:timeout:" + orderCode);

        return true;
    }
}
