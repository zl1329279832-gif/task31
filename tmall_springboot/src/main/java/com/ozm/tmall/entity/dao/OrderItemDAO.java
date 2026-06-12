package com.ozm.tmall.entity.dao;

import com.ozm.tmall.entity.pojo.Order;
import com.ozm.tmall.entity.pojo.OrderItem;
import com.ozm.tmall.entity.pojo.Product;
import com.ozm.tmall.entity.pojo.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface OrderItemDAO extends JpaRepository<OrderItem,Integer> {
    //一个订单可能包含多个商品
    List<OrderItem> findByOrderOrderByIdDesc(Order order);

    //通过产品找对应的订单数 一个product主键id对应多少个Pid
    List<OrderItem> findByProduct(Product product);

    //基于用户对象user，查询没有生成订单的订单项集合
    List<OrderItem> findByUserAndOrderIsNull(User user);

    @Query("SELECT COALESCE(SUM(oi.number), 0) FROM OrderItem oi " +
           "WHERE oi.user = ?1 AND oi.product = ?2 AND oi.order IS NOT NULL " +
           "AND oi.order.status <> 'delete' AND oi.order.payDate IS NOT NULL")
    int sumPurchasedByUserAndProduct(User user, Product product);

    @Modifying(clearAutomatically = true)
    @Query("UPDATE OrderItem oi SET oi.fulfillmentStatus = ?2, oi.shippedQuantity = ?3 " +
           "WHERE oi.id = ?1 AND oi.version = ?4")
    int updateFulfillmentStatus(int orderItemId, String newStatus, int shippedQuantity, int expectedVersion);

}
