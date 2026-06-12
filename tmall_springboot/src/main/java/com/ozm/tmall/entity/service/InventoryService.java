package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.ProductDAO;
import com.ozm.tmall.entity.pojo.Product;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.PostConstruct;
import java.util.*;

@Service
public class InventoryService {

    @Autowired
    ProductDAO productDAO;
    @Autowired
    RedisTemplate<String, Object> redisTemplate;

    private DefaultRedisScript<Long> decrementScript;
    private DefaultRedisScript<Long> releaseScript;
    private DefaultRedisScript<Long> confirmScript;
    private DefaultRedisScript<Long> restoreConfirmedScript;

    @PostConstruct
    public void init() {
        decrementScript = new DefaultRedisScript<>();
        decrementScript.setLocation(new ClassPathResource("lua/decrement_stock.lua"));
        decrementScript.setResultType(Long.class);

        releaseScript = new DefaultRedisScript<>();
        releaseScript.setLocation(new ClassPathResource("lua/release_stock.lua"));
        releaseScript.setResultType(Long.class);

        confirmScript = new DefaultRedisScript<>();
        confirmScript.setLocation(new ClassPathResource("lua/confirm_stock.lua"));
        confirmScript.setResultType(Long.class);

        restoreConfirmedScript = new DefaultRedisScript<>();
        restoreConfirmedScript.setLocation(new ClassPathResource("lua/restore_confirmed_stock.lua"));
        restoreConfirmedScript.setResultType(Long.class);
    }

    /**
     * 从 DB 初始化 Redis 库存缓存(如尚未初始化)
     */
    public void ensureStockInRedis(int productId) {
        String key = "stock:available:" + productId;
        if (Boolean.FALSE.equals(redisTemplate.hasKey(key))) {
            Product p = productDAO.findOne(productId);
            if (p != null) {
                redisTemplate.opsForValue().setIfAbsent(key, p.getStock());
                redisTemplate.opsForValue().setIfAbsent("stock:lock:" + productId, 0);
            }
        }
    }

    /**
     * 原子预占库存。
     * @return true = 预占成功, false = 库存不足
     */
    public boolean reserveStock(int productId, int quantity) {
        ensureStockInRedis(productId);
        String key = "stock:available:" + productId;
        Long result = redisTemplate.execute(
                decrementScript,
                Collections.singletonList(key),
                quantity
        );
        return result != null && result == 1L;
    }

    /**
     * 释放预占库存(取消/超时)
     */
    public void releaseStock(int productId, int quantity) {
        String key = "stock:available:" + productId;
        redisTemplate.execute(
                releaseScript,
                Collections.singletonList(key),
                quantity
        );
    }

    /**
     * 确认库存扣减(支付成功): 预占量减少, DB stock 同步扣减
     */
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public void confirmStock(int productId, int quantity) {
        String lockKey = "stock:lock:" + productId;
        redisTemplate.execute(
                confirmScript,
                Collections.singletonList(lockKey),
                quantity
        );
        // 同步 DB
        Product p = productDAO.findOne(productId);
        if (p != null) {
            p.setStock(Math.max(0, p.getStock() - quantity));
            productDAO.save(p);
        }
    }

    /**
     * 批量预占库存, all-or-nothing。
     * 任一商品预占失败则回滚前面已预占的。
     */
    public boolean batchReserveStock(Map<Integer, Integer> items) {
        List<Integer> reservedProductIds = new ArrayList<>();
        Map<Integer, Integer> reservedQuantities = new LinkedHashMap<>();
        try {
            for (Map.Entry<Integer, Integer> entry : items.entrySet()) {
                int pid = entry.getKey();
                int qty = entry.getValue();
                if (!reserveStock(pid, qty)) {
                    // 回滚已预占的
                    for (Integer rpid : reservedProductIds) {
                        releaseStock(rpid, reservedQuantities.get(rpid));
                    }
                    return false;
                }
                reservedProductIds.add(pid);
                reservedQuantities.put(pid, qty);
            }
            return true;
        } catch (Exception e) {
            for (Integer rpid : reservedProductIds) {
                releaseStock(rpid, reservedQuantities.get(rpid));
            }
            throw e;
        }
    }

    /**
     * 释放已确认的库存 (部分退款时, 将已永久扣减的库存回补到 available)。
     * Redis: available += qty; DB: product.stock += qty
     */
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public void releaseConfirmedStock(int productId, int quantity) {
        ensureStockInRedis(productId);
        String key = "stock:available:" + productId;
        redisTemplate.execute(
                restoreConfirmedScript,
                Collections.singletonList(key),
                quantity
        );
        // 同步 DB: 回补库存
        Product p = productDAO.findOne(productId);
        if (p != null) {
            p.setStock(p.getStock() + quantity);
            productDAO.save(p);
        }
    }
}
