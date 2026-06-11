package com.ozm.tmall.entity.dao;

import com.ozm.tmall.entity.pojo.Product;
import com.ozm.tmall.entity.pojo.Promotion;
import com.ozm.tmall.entity.pojo.PromotionProduct;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PromotionProductDAO extends JpaRepository<PromotionProduct, Integer> {
    List<PromotionProduct> findByPromotion(Promotion promotion);
    List<PromotionProduct> findByProduct(Product product);
}
