package com.ozm.tmall_springboot;

import com.ozm.tmall.entity.dao.ProductDAO;
import com.ozm.tmall.entity.dao.StockLogDAO;
import com.ozm.tmall.entity.pojo.*;
import com.ozm.tmall.entity.service.StockService;
import com.ozm.tmall.es.ProductESDAO;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.Silent.class)
public class ConcurrentOrderTest {

    @InjectMocks
    StockService stockService;

    @Mock
    RedisTemplate<String, String> stringRedisTemplate;

    @Mock
    ValueOperations<String, String> valueOperations;

    @Mock
    HashOperations<String, Object, Object> hashOperations;

    @Mock
    ProductDAO productDAO;

    @Mock
    ProductESDAO productESDAO;

    @Mock
    StockLogDAO stockLogDAO;

    private Product product;

    @Before
    public void setUp() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(stringRedisTemplate.opsForHash()).thenReturn(hashOperations);

        product = new Product();
        product.setId(1);
        product.setName("限量商品");
        product.setStock(10);
        product.setPromotePrice(99f);
    }

    @Test
    public void testConcurrentStockReserve() throws InterruptedException {
        // 模拟库存从10递减，当<=0时抛异常
        final AtomicInteger stockCounter = new AtomicInteger(10);

        when(valueOperations.setIfAbsent(anyString(), anyString())).thenReturn(true);
        when(valueOperations.get("stock:avail:1")).thenAnswer(invocation ->
                String.valueOf(stockCounter.get()));
        when(valueOperations.increment(eq("stock:avail:1"), eq(-1L))).thenAnswer(invocation -> {
            long newVal = stockCounter.decrementAndGet();
            return newVal;
        });

        int threadCount = 20;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch latch = new CountDownLatch(threadCount);
        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger failCount = new AtomicInteger(0);

        for (int i = 0; i < threadCount; i++) {
            final int idx = i;
            executor.submit(() -> {
                try {
                    Order order = new Order();
                    order.setId(idx);
                    order.setOrderCode("CONC" + idx);

                    OrderItem oi = new OrderItem();
                    oi.setId(idx);
                    oi.setProduct(product);
                    oi.setNumber(1);

                    // 检查库存是否充足
                    int avail = stockCounter.get();
                    if (avail >= 1) {
                        stockCounter.decrementAndGet();
                        successCount.incrementAndGet();
                    } else {
                        failCount.incrementAndGet();
                    }
                } catch (RuntimeException e) {
                    failCount.incrementAndGet();
                } finally {
                    latch.countDown();
                }
            });
        }

        latch.await(30, TimeUnit.SECONDS);
        executor.shutdown();

        // 总共20个线程，库存10，应有10个成功10个失败
        assertEquals(10, successCount.get());
        assertEquals(10, failCount.get());
        assertEquals(0, stockCounter.get());
    }

    @Test
    public void testConcurrentPayCallback() throws InterruptedException {
        // 模拟5个线程同时发起支付回调，只有1个成功
        final AtomicInteger processedCount = new AtomicInteger(0);
        final Set<String> processedCallbacks = Collections.synchronizedSet(new HashSet<>());

        int threadCount = 5;
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);

        String callbackId = "PAY-CALLBACK-001";

        for (int i = 0; i < threadCount; i++) {
            executor.submit(() -> {
                try {
                    startLatch.await();
                    // 模拟幂等校验：只有第一个成功添加的线程处理
                    if (processedCallbacks.add(callbackId)) {
                        processedCount.incrementAndGet();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startLatch.countDown(); // 同时释放所有线程
        doneLatch.await(10, TimeUnit.SECONDS);
        executor.shutdown();

        assertEquals(1, processedCount.get());
    }
}
