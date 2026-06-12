package com.ozm.tmall.entity.controller;

import com.ozm.tmall.entity.pojo.Order;
import com.ozm.tmall.entity.pojo.OrderItem;
import com.ozm.tmall.entity.service.FulfillmentService;
import com.ozm.tmall.entity.service.OrderItemService;
import com.ozm.tmall.entity.service.OrderService;
import com.ozm.tmall.util.Page4Navigator;
import com.ozm.tmall.util.Result;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.*;

@RestController
public class OrderController {

    @Autowired
    OrderService orderService;
    @Autowired
    OrderItemService orderItemService;
    @Autowired(required = false)
    FulfillmentService fulfillmentService;

    @GetMapping("/orders")
    public Page4Navigator<Order> list(
            @RequestParam(value = "start", defaultValue = "0") int start,
            @RequestParam(value = "size", defaultValue = "5") int size) throws Exception {
        start = start<0?0:start;
        Page4Navigator<Order> page =orderService.list(start, size, 5);
        orderItemService.fill(page.getContent());
        orderService.removeOrderFromOrderItem(page.getContent());
        return page;
    }

    // 原有整单发货 (向后兼容)
    @PutMapping("/deliveryOrder/{oid}")
    public Object deliveryOrder(@PathVariable int oid) throws IOException {
        Order o = orderService.get(oid);
        if (fulfillmentService != null) {
            // 使用分批发货: 全部项全量发货
            List<OrderItem> items = orderItemService.listByOrder(o);
            Map<Integer, Integer> shipments = new LinkedHashMap<>();
            for (OrderItem oi : items) {
                int remaining = oi.getNumber() - oi.getShippedQuantity();
                if (remaining > 0) {
                    shipments.put(oi.getId(), remaining);
                }
            }
            if (!shipments.isEmpty()) {
                fulfillmentService.batchShip(oid, shipments);
            }
        } else {
            o.setDeliveryDate(new Date());
            o.setStatus(OrderService.waitConfirm);
            orderService.update(o);
        }
        return Result.success();
    }

    // 分批发货 (新增)
    @PostMapping("/batchDeliveryOrder/{oid}")
    public Object batchDeliveryOrder(@PathVariable int oid,
                                     @RequestBody Map<Integer, Integer> shipments) {
        if (fulfillmentService == null) {
            return Result.fail("分批发货服务不可用");
        }
        try {
            fulfillmentService.batchShip(oid, shipments);
            return Result.success();
        } catch (RuntimeException e) {
            return Result.fail(e.getMessage());
        }
    }

}
