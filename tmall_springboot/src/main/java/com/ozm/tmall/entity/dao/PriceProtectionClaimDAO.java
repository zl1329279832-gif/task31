package com.ozm.tmall.entity.dao;

import com.ozm.tmall.entity.pojo.Order;
import com.ozm.tmall.entity.pojo.PriceProtectionClaim;
import com.ozm.tmall.entity.pojo.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PriceProtectionClaimDAO extends JpaRepository<PriceProtectionClaim, Integer> {

    List<PriceProtectionClaim> findByOrder(Order order);

    List<PriceProtectionClaim> findByUser(User user);

    List<PriceProtectionClaim> findByOrderAndStatus(Order order, String status);

    List<PriceProtectionClaim> findByOrderItem_IdAndStatus(int orderItemId, String status);
}
