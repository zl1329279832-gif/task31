package com.ozm.tmall.entity.dao;

import com.ozm.tmall.entity.pojo.Order;
import com.ozm.tmall.entity.pojo.PriceProtectionClaim;
import com.ozm.tmall.entity.pojo.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.Date;
import java.util.List;

public interface PriceProtectionClaimDAO extends JpaRepository<PriceProtectionClaim, Integer> {

    List<PriceProtectionClaim> findByOrderAndUser(Order order, User user);

    List<PriceProtectionClaim> findByStatus(String status);

    /**
     * 原子 CAS 状态转换: 仅当当前状态匹配 expectedStatus 时才更新。
     * @return 受影响行数: 1=成功, 0=已被其他操作抢先
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE PriceProtectionClaim c SET c.status = ?2, c.processDate = ?3, c.reason = ?4 " +
           "WHERE c.id = ?1 AND c.status = ?5")
    int updateStatusIf(int claimId, String newStatus, Date processDate, String reason, String expectedStatus);
}
