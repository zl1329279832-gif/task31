package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.OrderItemDAO;
import com.ozm.tmall.entity.dao.PurchaseLimitDAO;
import com.ozm.tmall.entity.pojo.Product;
import com.ozm.tmall.entity.pojo.PurchaseLimit;
import com.ozm.tmall.entity.pojo.User;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheConfig;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.util.Calendar;
import java.util.Date;

@Service
@CacheConfig(cacheNames = "purchaseLimits")
public class PurchaseLimitService {

    @Autowired
    PurchaseLimitDAO purchaseLimitDAO;

    @Autowired
    OrderItemDAO orderItemDAO;

    public void checkLimit(User user, Product product, int quantity) {
        PurchaseLimit limit = purchaseLimitDAO.findByProductAndEnabled(product, 1);
        if (limit == null) {
            return;
        }

        Date afterDate;
        if (limit.getLimitPeriodDays() > 0) {
            Calendar cal = Calendar.getInstance();
            cal.add(Calendar.DAY_OF_MONTH, -limit.getLimitPeriodDays());
            afterDate = cal.getTime();
        } else {
            afterDate = new Date(0);
        }

        int purchased = orderItemDAO.sumNumberByUserAndProductAndOrderCreatedAfter(user, product, afterDate);
        if (purchased + quantity > limit.getLimitPerUser()) {
            throw new RuntimeException("商品[" + product.getName() + "]限购" + limit.getLimitPerUser()
                    + "件，您已购买" + purchased + "件");
        }
    }

    @Cacheable(key = "'limit-'+#p0.id")
    public PurchaseLimit getLimit(Product product) {
        return purchaseLimitDAO.findByProductAndEnabled(product, 1);
    }

    @CacheEvict(allEntries = true)
    public void add(PurchaseLimit purchaseLimit) {
        purchaseLimitDAO.save(purchaseLimit);
    }

    @CacheEvict(allEntries = true)
    public void update(PurchaseLimit purchaseLimit) {
        purchaseLimitDAO.save(purchaseLimit);
    }

    @CacheEvict(allEntries = true)
    public void delete(int id) {
        purchaseLimitDAO.delete(id);
    }
}
