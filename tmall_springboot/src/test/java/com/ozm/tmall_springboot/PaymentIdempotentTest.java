package com.ozm.tmall_springboot;

import com.ozm.tmall.entity.dao.OrderDAO;
import com.ozm.tmall.entity.dao.PaymentRecordDAO;
import com.ozm.tmall.entity.pojo.Order;
import com.ozm.tmall.entity.pojo.PaymentRecord;
import com.ozm.tmall.entity.service.OrderService;
import com.ozm.tmall.entity.service.PaymentService;
import com.ozm.tmall.entity.service.StockService;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.Date;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.class)
public class PaymentIdempotentTest {

    @InjectMocks
    PaymentService paymentService;

    @Mock
    PaymentRecordDAO paymentRecordDAO;

    @Mock
    OrderDAO orderDAO;

    @Mock
    StockService stockService;

    @Mock
    OrderService orderService;

    @Mock
    RedisTemplate<String, String> stringRedisTemplate;

    @Mock
    ValueOperations<String, String> valueOperations;

    private Order order;

    @Before
    public void setUp() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);

        order = new Order();
        order.setId(1);
        order.setOrderCode("TEST20240101001");
        order.setStatus(OrderService.waitPay);
        order.setPayAmount(100f);
        order.setCreateDate(new Date());
    }

    @Test
    public void testFirstCallback() {
        String callbackId = "CB-001";
        when(valueOperations.setIfAbsent("payment:callback:" + callbackId, "TEST20240101001"))
                .thenReturn(true);
        when(paymentRecordDAO.findByCallbackId(callbackId)).thenReturn(null);
        when(orderDAO.findByOrderCode("TEST20240101001")).thenReturn(order);

        boolean result = paymentService.handleCallback(callbackId, "TEST20240101001", 100f);

        assertTrue(result);
        verify(stockService).confirmStock(order);
        verify(orderService).update(order);
        verify(paymentRecordDAO).save((PaymentRecord) any());
        assertEquals(OrderService.waitDelivery, order.getStatus());
    }

    @Test
    public void testDuplicateCallback() {
        String callbackId = "CB-001";
        // Redis中已存在
        when(valueOperations.setIfAbsent("payment:callback:" + callbackId, "TEST20240101001"))
                .thenReturn(false);

        boolean result = paymentService.handleCallback(callbackId, "TEST20240101001", 100f);

        assertFalse(result);
        verify(stockService, never()).confirmStock(any());
        verify(paymentRecordDAO, never()).save((PaymentRecord) any());
    }

    @Test
    public void testCallbackAfterExpire() {
        String callbackId = "CB-002";
        Order expiredOrder = new Order();
        expiredOrder.setId(2);
        expiredOrder.setOrderCode("TEST20240101002");
        expiredOrder.setStatus(OrderService.expired);

        when(valueOperations.setIfAbsent("payment:callback:" + callbackId, "TEST20240101002"))
                .thenReturn(true);
        when(paymentRecordDAO.findByCallbackId(callbackId)).thenReturn(null);
        when(orderDAO.findByOrderCode("TEST20240101002")).thenReturn(expiredOrder);

        boolean result = paymentService.handleCallback(callbackId, "TEST20240101002", 100f);

        assertFalse(result);
        verify(stockService, never()).confirmStock(any());
    }

    @Test
    public void testIsDuplicateCallbackRedisHit() {
        when(valueOperations.get("payment:callback:CB-001")).thenReturn("TEST20240101001");
        assertTrue(paymentService.isDuplicateCallback("CB-001"));
    }

    @Test
    public void testIsDuplicateCallbackDbHit() {
        when(valueOperations.get("payment:callback:CB-001")).thenReturn(null);
        PaymentRecord existing = new PaymentRecord();
        when(paymentRecordDAO.findByCallbackId("CB-001")).thenReturn(existing);
        assertTrue(paymentService.isDuplicateCallback("CB-001"));
    }

    @Test
    public void testIsNotDuplicate() {
        when(valueOperations.get("payment:callback:CB-NEW")).thenReturn(null);
        when(paymentRecordDAO.findByCallbackId("CB-NEW")).thenReturn(null);
        assertFalse(paymentService.isDuplicateCallback("CB-NEW"));
    }
}
