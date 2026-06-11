package com.ozm.tmall;

import com.ozm.tmall.entity.pojo.Category;
import com.ozm.tmall.entity.pojo.Product;
import org.junit.After;
import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class InventoryServiceTest extends BaseTest {

    private Product testProduct;

    private void setupProduct(int stock) {
        Category cat = createCategory("库存测试分类");
        testProduct = createProduct(cat, "库存测试商品", 100f, stock);
        // 初始化 Redis 库存
        inventoryService.ensureStockInRedis(testProduct.getId());
    }

    @After
    public void cleanRedis() {
        if (testProduct != null) {
            redisTemplate.delete("stock:available:" + testProduct.getId());
            redisTemplate.delete("stock:lock:" + testProduct.getId());
        }
    }

    @Test
    public void testReserveStockSuccess() {
        setupProduct(50);
        assertTrue(inventoryService.reserveStock(testProduct.getId(), 5));

        Object available = redisTemplate.opsForValue().get("stock:available:" + testProduct.getId());
        assertEquals(45L, ((Number) available).longValue());

        Object locked = redisTemplate.opsForValue().get("stock:lock:" + testProduct.getId());
        assertEquals(5L, ((Number) locked).longValue());
    }

    @Test
    public void testReserveStockInsufficient() {
        setupProduct(3);
        assertFalse(inventoryService.reserveStock(testProduct.getId(), 5));

        // 库存不变
        Object available = redisTemplate.opsForValue().get("stock:available:" + testProduct.getId());
        assertEquals(3L, ((Number) available).longValue());
    }

    @Test
    public void testReleaseStock() {
        setupProduct(50);
        assertTrue(inventoryService.reserveStock(testProduct.getId(), 10));
        inventoryService.releaseStock(testProduct.getId(), 10);

        Object available = redisTemplate.opsForValue().get("stock:available:" + testProduct.getId());
        assertEquals(50L, ((Number) available).longValue());

        Object locked = redisTemplate.opsForValue().get("stock:lock:" + testProduct.getId());
        assertEquals(0L, ((Number) locked).longValue());
    }

    @Test
    public void testConfirmStock() {
        setupProduct(50);
        assertTrue(inventoryService.reserveStock(testProduct.getId(), 10));
        inventoryService.confirmStock(testProduct.getId(), 10);

        // lock 应该减少
        Object locked = redisTemplate.opsForValue().get("stock:lock:" + testProduct.getId());
        assertEquals(0L, ((Number) locked).longValue());

        // DB stock 应该减少
        Product updated = productDAO.findOne(testProduct.getId());
        assertEquals(40, updated.getStock());
    }

    @Test
    public void testBatchReserveAllOrNothing() {
        Category cat = createCategory("批量库存分类");
        Product p1 = createProduct(cat, "商品A", 100f, 10);
        Product p2 = createProduct(cat, "商品B", 100f, 2); // 只有2件

        inventoryService.ensureStockInRedis(p1.getId());
        inventoryService.ensureStockInRedis(p2.getId());

        java.util.Map<Integer, Integer> stockMap = new java.util.LinkedHashMap<>();
        stockMap.put(p1.getId(), 5);
        stockMap.put(p2.getId(), 5); // 超过 p2 库存

        boolean result = inventoryService.batchReserveStock(stockMap);
        assertFalse(result);

        // p1 的库存应该回滚到原始值
        Object p1Available = redisTemplate.opsForValue().get("stock:available:" + p1.getId());
        assertEquals(10L, ((Number) p1Available).longValue());

        // 清理
        redisTemplate.delete("stock:available:" + p1.getId());
        redisTemplate.delete("stock:lock:" + p1.getId());
        redisTemplate.delete("stock:available:" + p2.getId());
        redisTemplate.delete("stock:lock:" + p2.getId());
    }

    @Test
    public void testConcurrentReserveStock() throws Exception {
        setupProduct(10); // 只有 10 件库存

        int threads = 50;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch latch = new CountDownLatch(threads);
        AtomicInteger successCount = new AtomicInteger(0);

        for (int i = 0; i < threads; i++) {
            executor.submit(() -> {
                try {
                    if (inventoryService.reserveStock(testProduct.getId(), 1)) {
                        successCount.incrementAndGet();
                    }
                } finally {
                    latch.countDown();
                }
            });
        }
        latch.await(10, TimeUnit.SECONDS);
        executor.shutdown();

        // 恰好 10 个成功
        assertEquals(10, successCount.get());

        // Redis 可用库存为 0
        Object available = redisTemplate.opsForValue().get("stock:available:" + testProduct.getId());
        assertEquals(0L, ((Number) available).longValue());

        // Redis 锁定库存为 10
        Object locked = redisTemplate.opsForValue().get("stock:lock:" + testProduct.getId());
        assertEquals(10L, ((Number) locked).longValue());
    }
}
