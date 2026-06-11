package com.ozm.tmall.entity.dao;

import com.ozm.tmall.entity.pojo.Product;
import com.ozm.tmall.entity.pojo.PurchaseLimit;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PurchaseLimitDAO extends JpaRepository<PurchaseLimit, Integer> {
    PurchaseLimit findByProductAndEnabled(Product product, boolean enabled);
}
