package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.OrderDAO;
import com.ozm.tmall.entity.dao.OrderDiscountDAO;
import com.ozm.tmall.entity.dao.OrderItemDiscountDAO;
import com.ozm.tmall.entity.pojo.*;
import com.ozm.tmall.util.Page4Navigator;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheConfig;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Calendar;
import java.util.List;
import java.util.Map;

@Service
@CacheConfig(cacheNames = "orders")
public class OrderService {

    public static final String waitPay = "waitPay";
    public static final String waitDelivery = "waitDelivery";
    public static final String waitConfirm = "waitConfirm";
    public static final String waitReview = "waitReview";
    public static final String finish = "finish";
    public static final String delete = "delete";
    public static final String expired = "expired";

    @Autowired
    OrderDAO orderDAO;
    @Autowired
    OrderItemService orderItemService;
    @Autowired
    StockService stockService;
    @Autowired
    PromotionEngine promotionEngine;
    @Autowired
    PurchaseLimitService purchaseLimitService;
    @Autowired
    OrderDiscountDAO orderDiscountDAO;
    @Autowired
    OrderItemDiscountDAO orderItemDiscountDAO;

    @Cacheable(key="'orders-page-'+#p0+ '-' + #p1")
    public Page4Navigator<Order> list(int start,int size,int navigatePages){
        Sort sort = new Sort(Sort.Direction.DESC,"id");
        Pageable pageable = new PageRequest(start,size,sort);
        Page pageFromJpa = orderDAO.findAll(pageable);
        return new Page4Navigator<>(pageFromJpa,navigatePages);

    }

    //removeOrderFromOrderItem
    public void removeOrderFromOrderItem(List<Order> orders){
        //从列表中取出每个order，获得每个order下的orderItem，再将OrderItem下的Order删除
        for(Order order:orders){
            removeOrderFromOrderItem(order);
        }
    }

    public void removeOrderFromOrderItem(Order order){
        List<OrderItem> orderItems = order.getOrderItems();
        //将list中的OrderItem中的每个Order设置为空
        for (OrderItem orderItem:orderItems){
            orderItem.setOrder(null);
        }
    }

    @Cacheable(key="'orders-one-'+ #p0")
    //获得单个数据
    public Order get(int id){
        return orderDAO.findOne(id);
    }

    @CacheEvict(allEntries=true)
    //如果发货就更新数据
    public void update(Order bean) {
        orderDAO.save(bean);
    }

    //添加为每个订单项添加订单
    @CacheEvict(allEntries=true)
    @Transactional(propagation= Propagation.REQUIRED,rollbackForClassName="Exception")
    public float add(Order order, List<OrderItem> ois) {
        float total = 0;
        //添加订单到数据库
        add(order);

        for (OrderItem oi: ois) {
            oi.setOrder(order);
            orderItemService.update(oi);
            total+=oi.getProduct().getPromotePrice()*oi.getNumber();
        }
        return total;
    }

    @CacheEvict(allEntries=true)
    @Transactional(propagation= Propagation.REQUIRED,rollbackForClassName="Exception")
    public float add(Order order, List<OrderItem> ois, User user) {
        // 1. 限购校验
        for (OrderItem oi : ois) {
            purchaseLimitService.checkLimit(user, oi.getProduct(), oi.getNumber());
        }

        // 2. 促销计算
        PromotionResult promoResult = promotionEngine.calculate(ois, user);

        // 3. 设置订单金额字段
        order.setOriginalTotal(promoResult.getOriginalTotal());
        order.setDiscountTotal(promoResult.getDiscountTotal());
        order.setPayAmount(promoResult.getPayAmount());

        // 4. 设置过期时间(30分钟)
        Calendar cal = Calendar.getInstance();
        cal.add(Calendar.MINUTE, 30);
        order.setExpireDate(cal.getTime());

        // 5. 保存订单
        add(order);

        // 6. 为每个OrderItem设置价格快照和分摊优惠
        for (OrderItem oi : ois) {
            oi.setOrder(order);
            oi.setUnitPrice(oi.getProduct().getPromotePrice());
            oi.setLineTotal(oi.getUnitPrice() * oi.getNumber());
            float itemDiscount = promoResult.getItemDiscountMap()
                    .getOrDefault(oi.getId(), 0f);
            oi.setDiscountAmount(itemDiscount);
            oi.setPayAmount(oi.getLineTotal() - itemDiscount);
            orderItemService.update(oi);
        }

        // 7. 保存订单级优惠明细
        for (PromotionResult.PromotionDetail detail : promoResult.getDetails()) {
            OrderDiscount od = new OrderDiscount();
            od.setOrder(order);
            od.setPromotionType(detail.getPromotionType());
            od.setPromotionName(detail.getPromotionName());
            od.setDiscountAmount(detail.getDiscountAmount());
            orderDiscountDAO.save(od);

            for (Map.Entry<Integer, Float> entry : detail.getItemShareMap().entrySet()) {
                OrderItemDiscount oid = new OrderItemDiscount();
                oid.setOrderItem(orderItemService.get(entry.getKey()));
                oid.setDiscountAmount(entry.getValue());
                orderItemDiscountDAO.save(oid);
            }
        }

        // 8. Redis库存预占
        stockService.reserveStock(order, ois);

        return promoResult.getPayAmount();
    }

    @CacheEvict(allEntries=true)
    @Transactional(propagation= Propagation.REQUIRED,rollbackForClassName="Exception")
    public void cancelOrder(Order order) {
        order.setStatus(OrderService.delete);
        update(order);
        stockService.releaseStock(order);
    }

    @CacheEvict(allEntries=true)
    //添加订单
    public void add(Order order){
        orderDAO.save(order);
    }


    //根据用户和订单的对应状态获取商品（状态非delete）
    @Cacheable(key="'orders-uid-'+ #p0.id")
    public List<Order>  listByUserWithoutDelete(User user){
        List<Order> orders =listByUserAndNotDeleted(user);
        //将订单项的数据填充到对应的订单中，然后返回全部信息= 订单项+订单信息
        //order.setTotal(total);
        //order.setOrderItems(orderItems);
        //rder.setTotalNumber(totalNumber);
        orderItemService.fill(orders);
        return orders;
    }

    @Cacheable(key="'orders-uid-'+ #p0.id")
    public List<Order> listByUserAndNotDeleted(User user) {
        //获取状态非delete的订单list
        return orderDAO.findByUserAndStatusNotOrderByIdDesc(user, OrderService.delete);
    }

    public void cacl(Order o) {
        List<OrderItem> orderItems = o.getOrderItems();
        float total = 0;
        for (OrderItem orderItem : orderItems) {
            if (orderItem.getPayAmount() > 0) {
                total += orderItem.getPayAmount();
            } else {
                total += orderItem.getProduct().getPromotePrice() * orderItem.getNumber();
            }
        }
        o.setTotal(total);
    }





}
