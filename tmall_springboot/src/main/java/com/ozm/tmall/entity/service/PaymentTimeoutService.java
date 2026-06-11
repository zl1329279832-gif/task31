package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.OrderDAO;
import com.ozm.tmall.entity.pojo.Order;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.Date;
import java.util.List;

@Service
public class PaymentTimeoutService {

    private static final Logger logger = LoggerFactory.getLogger(PaymentTimeoutService.class);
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
                boolean cancelled = orderService.cancelOrder(order.getId());
                if (cancelled) {
                    logger.info("超时取消订单: id={}, orderCode={}", order.getId(), order.getOrderCode());
                } else {
                    logger.debug("订单已非待支付状态, 跳过: id={}", order.getId());
                }
            } catch (Exception e) {
                logger.warn("取消超时订单失败: id={}, error={}", order.getId(), e.getMessage());
            }
        }
    }
}
