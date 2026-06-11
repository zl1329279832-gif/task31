package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.OrderDAO;
import com.ozm.tmall.entity.pojo.Order;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.Date;
import java.util.List;

@Service
public class PaymentTimeoutService {

    private static final int PAYMENT_TIMEOUT_MINUTES = 30;

    @Autowired
    OrderDAO orderDAO;
    @Autowired
    OrderService orderService;

    /**
     * 每 60 秒扫描超时未支付的订单，自动取消并释放库存。
     */
    @Scheduled(fixedDelay = 60000)
    public void checkTimeoutOrders() {
        Date cutoff = new Date(System.currentTimeMillis() - PAYMENT_TIMEOUT_MINUTES * 60 * 1000);
        List<Order> expiredOrders = orderDAO.findByStatusAndCreateDateBefore(OrderService.waitPay, cutoff);

        for (Order order : expiredOrders) {
            try {
                orderService.cancelOrder(order.getId());
            } catch (Exception e) {
                // 日志记录, 下次扫描会重试
            }
        }
    }
}
