package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.*;
import com.ozm.tmall.entity.pojo.*;
import com.ozm.tmall.es.ProductESDAO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheConfig;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
@CacheConfig(cacheNames = "promotions")
public class PromotionService {

    @Autowired
    PromotionDAO promotionDAO;

    @Autowired
    PromotionCategoryDAO promotionCategoryDAO;

    @Autowired
    PromotionProductDAO promotionProductDAO;

    @Autowired
    ProductDAO productDAO;

    @Autowired
    ProductESDAO productESDAO;

    @Cacheable(key = "'promotions-active'")
    public List<Promotion> listActive() {
        Date now = new Date();
        return promotionDAO.findByEnabledAndStartDateBeforeAndEndDateAfterOrderByPriorityAsc(1, now, now);
    }

    public List<Promotion> listByProduct(Product product) {
        List<Promotion> result = new ArrayList<>();
        List<PromotionProduct> pps = promotionProductDAO.findByProduct(product);
        for (PromotionProduct pp : pps) {
            Promotion promo = pp.getPromotion();
            if (promo.isActive()) {
                result.add(promo);
            }
        }
        List<PromotionCategory> pcs = promotionCategoryDAO.findByCategory(product.getCategory());
        for (PromotionCategory pc : pcs) {
            Promotion promo = pc.getPromotion();
            if (promo.isActive()) {
                result.add(promo);
            }
        }
        return result;
    }

    @Cacheable(key = "'promotion-one-'+#p0")
    public Promotion get(int id) {
        return promotionDAO.findOne(id);
    }

    @CacheEvict(allEntries = true)
    public void add(Promotion promotion) {
        promotionDAO.save(promotion);
        syncAffectedProductsToES(promotion);
    }

    @CacheEvict(allEntries = true)
    public void update(Promotion promotion) {
        promotionDAO.save(promotion);
        syncAffectedProductsToES(promotion);
    }

    @CacheEvict(allEntries = true)
    public void delete(int id) {
        Promotion promotion = promotionDAO.findOne(id);
        if (promotion != null) {
            syncAffectedProductsToES(promotion);
            promotionDAO.delete(id);
        }
    }

    public List<Promotion> list() {
        return promotionDAO.findAll();
    }

    public List<PromotionProduct> listPromotionProducts(Promotion promotion) {
        return promotionProductDAO.findByPromotion(promotion);
    }

    public List<PromotionCategory> listPromotionCategories(Promotion promotion) {
        return promotionCategoryDAO.findByPromotion(promotion);
    }

    private void syncAffectedProductsToES(Promotion promotion) {
        Set<Integer> synced = new HashSet<>();
        List<PromotionProduct> pps = promotionProductDAO.findByPromotion(promotion);
        for (PromotionProduct pp : pps) {
            if (synced.add(pp.getProduct().getId())) {
                productESDAO.save(pp.getProduct());
            }
        }
        List<PromotionCategory> pcs = promotionCategoryDAO.findByPromotion(promotion);
        for (PromotionCategory pc : pcs) {
            List<Product> products = productDAO.findByCategoryOrderById(pc.getCategory());
            for (Product product : products) {
                if (synced.add(product.getId())) {
                    productESDAO.save(product);
                }
            }
        }
    }
}
