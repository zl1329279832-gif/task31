package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.OrderDAO;
import com.ozm.tmall.entity.dao.PaymentRecordDAO;
import com.ozm.tmall.entity.pojo.Order;
import com.ozm.tmall.entity.pojo.PaymentRecord;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheConfig;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;
import java.util.concurrent.TimeUnit;

@Service
@CacheConfig(cacheNames = "payments")
public class PaymentService {

    private static final String CALLBACK_PREFIX = "payment:callback:";

    @Autowired
    PaymentRecordDAO paymentRecordDAO;

    @Autowired
    OrderDAO orderDAO;

    @Autowired
    StockService stockService;

    @Autowired
    OrderService orderService;

    @Autowired
    RedisTemplate<String, String> stringRedisTemplate;

    public boolean isDuplicateCallback(String callbackId) {
        String redisKey = CALLBACK_PREFIX + callbackId;
        String existing = stringRedisTemplate.opsForValue().get(redisKey);
        if (existing != null) {
            return true;
        }
        PaymentRecord record = paymentRecordDAO.findByCallbackId(callbackId);
        return record != null;
    }

    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public boolean handleCallback(String callbackId, String orderCode, float amount) {
        // 第一层: Redis快速判重
        String redisKey = CALLBACK_PREFIX + callbackId;
        Boolean isNew = stringRedisTemplate.opsForValue().setIfAbsent(redisKey, orderCode);
        if (!Boolean.TRUE.equals(isNew)) {
            return false;
        }
        stringRedisTemplate.expire(redisKey, 24, TimeUnit.HOURS);

        // 第二层: MySQL持久化判重
        PaymentRecord existing = paymentRecordDAO.findByCallbackId(callbackId);
        if (existing != null) {
            return false;
        }

        // 查询订单
        Order order = orderDAO.findByOrderCode(orderCode);
        if (order == null || !OrderService.waitPay.equals(order.getStatus())) {
            return false;
        }

        // 确认库存扣减
        stockService.confirmStock(order);

        // 更新订单状态
        order.setStatus(OrderService.waitDelivery);
        order.setPayDate(new Date());
        orderService.update(order);

        // 记录支付流水
        PaymentRecord record = new PaymentRecord();
        record.setOrder(order);
        record.setOrderCode(orderCode);
        record.setAmount(amount);
        record.setStatus("SUCCESS");
        record.setCallbackId(callbackId);
        record.setCreateDate(new Date());
        record.setUpdateDate(new Date());
        paymentRecordDAO.save(record);

        return true;
    }

    public PaymentRecord getByOrder(Order order) {
        return paymentRecordDAO.findByOrder(order);
    }
}
