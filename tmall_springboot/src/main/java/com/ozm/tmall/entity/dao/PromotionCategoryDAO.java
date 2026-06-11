package com.ozm.tmall.entity.dao;

import com.ozm.tmall.entity.pojo.Category;
import com.ozm.tmall.entity.pojo.Promotion;
import com.ozm.tmall.entity.pojo.PromotionCategory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PromotionCategoryDAO extends JpaRepository<PromotionCategory, Integer> {
    List<PromotionCategory> findByPromotion(Promotion promotion);
    List<PromotionCategory> findByCategory(Category category);
}
