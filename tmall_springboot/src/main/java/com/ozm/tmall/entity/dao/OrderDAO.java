package com.ozm.tmall.entity.dao;

import com.ozm.tmall.entity.pojo.Order;
import com.ozm.tmall.entity.pojo.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.Date;
import java.util.List;

public interface OrderDAO extends JpaRepository<Order,Integer>{
    public List<Order> findByUserAndStatusNotOrderByIdDesc(User user, String status);

    List<Order> findByStatusAndCreateDateBefore(String status, Date cutoff);

    /**
     * 原子 CAS 状态转换: 仅当当前状态匹配 expectedStatus 时才更新。
     * @return 受影响行数: 1=转换成功, 0=已被其他操作抢先
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Order o SET o.status = ?2 WHERE o.id = ?1 AND o.status = ?3")
    int updateStatusIf(int orderId, String newStatus, String expectedStatus);

    @Query("SELECT o FROM Order o WHERE o.status = ?1 AND o.priceProtectionExpireDate IS NOT NULL " +
           "AND o.priceProtectionExpireDate < ?2")
    List<Order> findExpiredPriceProtection(String status, Date now);
}
