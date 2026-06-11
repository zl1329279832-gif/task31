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

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class StockServiceIntegrationTest {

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
    private Order order;
    private OrderItem orderItem;

    @Before
    public void setUp() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(stringRedisTemplate.opsForHash()).thenReturn(hashOperations);

        product = new Product();
        product.setId(1);
        product.setName("测试商品");
        product.setStock(10);
        product.setPromotePrice(100f);

        order = new Order();
        order.setId(1);
        order.setOrderCode("TEST20240101001");

        orderItem = new OrderItem();
        orderItem.setId(1);
        orderItem.setProduct(product);
        orderItem.setNumber(3);
    }

    @Test
    public void testReserveAndConfirm() {
        // 预占
        when(valueOperations.setIfAbsent(anyString(), anyString())).thenReturn(true);
        when(valueOperations.get("stock:avail:1")).thenReturn("10");

        stockService.reserveStock(order, Arrays.asList(orderItem));

        verify(valueOperations).increment("stock:avail:1", -3L);
        verify(hashOperations).put("stock:reserve:TEST20240101001", "1", "3");

        // 确认
        Map<Object, Object> reserveMap = new HashMap<>();
        reserveMap.put("1", "3");
        when(hashOperations.entries("stock:reserve:TEST20240101001")).thenReturn(reserveMap);
        when(productDAO.findOne(1)).thenReturn(product);

        stockService.confirmStock(order);

        assertEquals(7, product.getStock());
        verify(productDAO).save(product);
        verify(productESDAO).save(product);
        verify(stringRedisTemplate).delete("stock:reserve:TEST20240101001");
    }

    @Test
    public void testReserveAndRelease() {
        // 预占
        when(valueOperations.setIfAbsent(anyString(), anyString())).thenReturn(true);
        when(valueOperations.get("stock:avail:1")).thenReturn("10");

        stockService.reserveStock(order, Arrays.asList(orderItem));

        // 释放
        Map<Object, Object> reserveMap = new HashMap<>();
        reserveMap.put("1", "3");
        when(hashOperations.entries("stock:reserve:TEST20240101001")).thenReturn(reserveMap);
        when(productDAO.findOne(1)).thenReturn(product);

        stockService.releaseStock(order);

        verify(valueOperations).increment("stock:avail:1", 3L);
        verify(stringRedisTemplate).delete("stock:reserve:TEST20240101001");
    }

    @Test(expected = RuntimeException.class)
    public void testReserveInsufficientStock() {
        when(valueOperations.setIfAbsent(anyString(), anyString())).thenReturn(true);
        when(valueOperations.get("stock:avail:1")).thenReturn("2");

        stockService.reserveStock(order, Arrays.asList(orderItem)); // 需要3，只有2
    }

    @Test
    public void testDoubleRelease() {
        // 第一次释放
        Map<Object, Object> reserveMap = new HashMap<>();
        reserveMap.put("1", "3");
        when(hashOperations.entries("stock:reserve:TEST20240101001"))
                .thenReturn(reserveMap)
                .thenReturn(Collections.emptyMap());
        when(productDAO.findOne(1)).thenReturn(product);

        stockService.releaseStock(order);
        stockService.releaseStock(order); // 第二次释放应幂等

        // increment应该只被调用一次
        verify(valueOperations, times(1)).increment("stock:avail:1", 3L);
    }

    @Test
    public void testGetAvailableStockFromRedis() {
        when(valueOperations.get("stock:avail:1")).thenReturn("7");
        int available = stockService.getAvailableStock(product);
        assertEquals(7, available);
    }

    @Test
    public void testGetAvailableStockInitFromDB() {
        when(valueOperations.get("stock:avail:1")).thenReturn(null);
        int available = stockService.getAvailableStock(product);
        assertEquals(10, available);
        verify(valueOperations).set("stock:avail:1", "10");
    }
}
