package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.OrderDAO;
import com.ozm.tmall.entity.dao.ProductDAO;
import com.ozm.tmall.entity.pojo.Order;
import com.ozm.tmall.entity.pojo.Product;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Date;
import java.util.List;

@Component
public class OrderExpireScheduler {

    @Autowired
    OrderDAO orderDAO;

    @Autowired
    StockService stockService;

    @Autowired
    OrderService orderService;

    @Autowired
    ProductDAO productDAO;

    @Scheduled(fixedRate = 60000)
    public void scanExpiredOrders() {
        Date now = new Date();
        List<Order> expiredOrders = orderDAO.findByStatusAndExpireDateBefore(
                OrderService.waitPay, now);

        for (Order order : expiredOrders) {
            try {
                stockService.releaseStock(order);
                order.setStatus(OrderService.expired);
                orderService.update(order);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    @Scheduled(fixedRate = 3600000)
    public void calibrateStock() {
        List<Product> allProducts = productDAO.findAll();
        for (Product product : allProducts) {
            try {
                stockService.calibrate(product);
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }
}
