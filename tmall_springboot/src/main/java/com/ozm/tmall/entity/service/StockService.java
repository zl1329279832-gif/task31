package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.StockLogDAO;
import com.ozm.tmall.entity.pojo.Order;
import com.ozm.tmall.entity.pojo.OrderItem;
import com.ozm.tmall.entity.pojo.Product;
import com.ozm.tmall.entity.pojo.StockLog;
import com.ozm.tmall.entity.dao.ProductDAO;
import com.ozm.tmall.es.ProductESDAO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.concurrent.TimeUnit;

@Service
public class StockService {

    private static final String STOCK_AVAIL_PREFIX = "stock:avail:";
    private static final String STOCK_RESERVE_PREFIX = "stock:reserve:";
    private static final String STOCK_LOCK_PREFIX = "stock:reserve:lock:";
    private static final int RESERVE_TTL_MINUTES = 30;
    private static final int LOCK_EXPIRE_SECONDS = 5;
    private static final int MAX_RETRY = 3;

    @Autowired
    RedisTemplate<String, String> stringRedisTemplate;

    @Autowired
    ProductDAO productDAO;

    @Autowired
    ProductESDAO productESDAO;

    @Autowired
    StockLogDAO stockLogDAO;

    public int getAvailableStock(Product product) {
        String key = STOCK_AVAIL_PREFIX + product.getId();
        String val = stringRedisTemplate.opsForValue().get(key);
        if (val == null) {
            int stock = product.getStock();
            stringRedisTemplate.opsForValue().set(key, String.valueOf(stock));
            return stock;
        }
        return Integer.parseInt(val);
    }

    public void reserveStock(Order order, List<OrderItem> items) {
        List<OrderItem> reserved = new ArrayList<>();
        try {
            for (OrderItem oi : items) {
                reserveSingleItem(order, oi);
                reserved.add(oi);
            }
            String reserveKey = STOCK_RESERVE_PREFIX + order.getOrderCode();
            stringRedisTemplate.expire(reserveKey, RESERVE_TTL_MINUTES, TimeUnit.MINUTES);
        } catch (RuntimeException e) {
            for (OrderItem oi : reserved) {
                rollbackSingleItem(order, oi);
            }
            throw e;
        }
    }

    private void reserveSingleItem(Order order, OrderItem oi) {
        int productId = oi.getProduct().getId();
        String lockKey = STOCK_LOCK_PREFIX + productId;
        String requestId = UUID.randomUUID().toString();

        boolean locked = false;
        for (int i = 0; i < MAX_RETRY; i++) {
            locked = tryLock(lockKey, requestId, LOCK_EXPIRE_SECONDS);
            if (locked) break;
            try {
                Thread.sleep(100);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new RuntimeException("库存预占被中断");
            }
        }
        if (!locked) {
            throw new RuntimeException("商品[" + oi.getProduct().getName() + "]库存操作繁忙，请稍后重试");
        }

        try {
            String availKey = STOCK_AVAIL_PREFIX + productId;
            String val = stringRedisTemplate.opsForValue().get(availKey);
            if (val == null) {
                int stock = oi.getProduct().getStock();
                stringRedisTemplate.opsForValue().set(availKey, String.valueOf(stock));
                val = String.valueOf(stock);
            }

            int available = Integer.parseInt(val);
            if (available < oi.getNumber()) {
                throw new RuntimeException("商品[" + oi.getProduct().getName() + "]库存不足，当前可用: " + available);
            }

            stringRedisTemplate.opsForValue().increment(availKey, -oi.getNumber());

            String reserveKey = STOCK_RESERVE_PREFIX + order.getOrderCode();
            stringRedisTemplate.opsForHash().put(reserveKey,
                    String.valueOf(productId), String.valueOf(oi.getNumber()));

            StockLog log = new StockLog();
            log.setProduct(oi.getProduct());
            log.setOrder(order);
            log.setOrderCode(order.getOrderCode());
            log.setQuantity(oi.getNumber());
            log.setAction(StockLog.ACTION_RESERVE);
            log.setCreateDate(new Date());
            stockLogDAO.save(log);
        } finally {
            releaseLock(lockKey, requestId);
        }
    }

    private void rollbackSingleItem(Order order, OrderItem oi) {
        String availKey = STOCK_AVAIL_PREFIX + oi.getProduct().getId();
        stringRedisTemplate.opsForValue().increment(availKey, oi.getNumber());

        String reserveKey = STOCK_RESERVE_PREFIX + order.getOrderCode();
        stringRedisTemplate.opsForHash().delete(reserveKey, String.valueOf(oi.getProduct().getId()));
    }

    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public void confirmStock(Order order) {
        String reserveKey = STOCK_RESERVE_PREFIX + order.getOrderCode();
        Map<Object, Object> reserveMap = stringRedisTemplate.opsForHash().entries(reserveKey);
        if (reserveMap.isEmpty()) {
            return;
        }

        for (Map.Entry<Object, Object> entry : reserveMap.entrySet()) {
            int productId = Integer.parseInt(entry.getKey().toString());
            int quantity = Integer.parseInt(entry.getValue().toString());

            Product product = productDAO.findOne(productId);
            if (product == null) {
                throw new RuntimeException("商品不存在: " + productId);
            }
            if (product.getStock() < quantity) {
                throw new RuntimeException("商品[" + product.getName() + "]库存扣减失败");
            }

            product.setStock(product.getStock() - quantity);
            productDAO.save(product);
            productESDAO.save(product);

            StockLog log = new StockLog();
            log.setProduct(product);
            log.setOrder(order);
            log.setOrderCode(order.getOrderCode());
            log.setQuantity(quantity);
            log.setAction(StockLog.ACTION_CONFIRM);
            log.setCreateDate(new Date());
            stockLogDAO.save(log);
        }

        stringRedisTemplate.delete(reserveKey);
    }

    public void releaseStock(Order order) {
        String reserveKey = STOCK_RESERVE_PREFIX + order.getOrderCode();
        Map<Object, Object> reserveMap = stringRedisTemplate.opsForHash().entries(reserveKey);
        if (reserveMap.isEmpty()) {
            return;
        }

        for (Map.Entry<Object, Object> entry : reserveMap.entrySet()) {
            int productId = Integer.parseInt(entry.getKey().toString());
            int quantity = Integer.parseInt(entry.getValue().toString());

            String availKey = STOCK_AVAIL_PREFIX + productId;
            stringRedisTemplate.opsForValue().increment(availKey, quantity);

            Product product = productDAO.findOne(productId);
            StockLog log = new StockLog();
            log.setProduct(product);
            log.setOrder(order);
            log.setOrderCode(order.getOrderCode());
            log.setQuantity(-quantity);
            log.setAction(StockLog.ACTION_RELEASE);
            log.setCreateDate(new Date());
            stockLogDAO.save(log);
        }

        stringRedisTemplate.delete(reserveKey);
    }

    public void calibrate(Product product) {
        int mysqlStock = product.getStock();
        String availKey = STOCK_AVAIL_PREFIX + product.getId();
        stringRedisTemplate.opsForValue().set(availKey, String.valueOf(mysqlStock));
    }

    private boolean tryLock(String lockKey, String requestId, int expireSeconds) {
        Boolean result = stringRedisTemplate.opsForValue().setIfAbsent(lockKey, requestId);
        if (Boolean.TRUE.equals(result)) {
            stringRedisTemplate.expire(lockKey, expireSeconds, TimeUnit.SECONDS);
            return true;
        }
        return false;
    }

    private void releaseLock(String lockKey, String requestId) {
        String val = stringRedisTemplate.opsForValue().get(lockKey);
        if (requestId.equals(val)) {
            stringRedisTemplate.delete(lockKey);
        }
    }
}
