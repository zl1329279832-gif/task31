package com.ozm.tmall.entity.dao;

import com.ozm.tmall.entity.pojo.Promotion;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Date;
import java.util.List;

public interface PromotionDAO extends JpaRepository<Promotion, Integer> {
    List<Promotion> findByEnabledAndStartDateBeforeAndEndDateAfterOrderByPriorityAsc(
            int enabled, Date now1, Date now2);
    List<Promotion> findByType(String type);
}
