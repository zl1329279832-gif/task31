package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.OrderItemDAO;
import com.ozm.tmall.entity.dao.PurchaseLimitDAO;
import com.ozm.tmall.entity.pojo.Product;
import com.ozm.tmall.entity.pojo.PurchaseLimit;
import com.ozm.tmall.entity.pojo.User;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class PurchaseLimitService {

    @Autowired
    PurchaseLimitDAO purchaseLimitDAO;
    @Autowired
    OrderItemDAO orderItemDAO;

    /**
     * 检查用户是否可以购买指定数量的商品。
     * @return true = 允许购买, false = 超出限购
     */
    public boolean checkLimit(User user, Product product, int quantity) {
        PurchaseLimit limit = purchaseLimitDAO.findByProductAndEnabled(product, true);
        if (limit == null) {
            return true; // 无限购规则
        }
        int alreadyPurchased = orderItemDAO.sumPurchasedByUserAndProduct(user, product);
        return (alreadyPurchased + quantity) <= limit.getMaxQuantity();
    }
}
