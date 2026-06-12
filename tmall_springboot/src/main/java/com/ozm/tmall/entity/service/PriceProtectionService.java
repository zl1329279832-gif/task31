package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.OrderItemRefundDAO;
import com.ozm.tmall.entity.dao.PriceProtectionClaimDAO;
import com.ozm.tmall.entity.dao.ProductDAO;
import com.ozm.tmall.entity.pojo.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheConfig;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Date;
import java.util.List;

@Service
@CacheConfig(cacheNames = "priceProtection")
public class PriceProtectionService {

    public static final int DEFAULT_PROTECTION_DAYS = 7;

    @Autowired
    PriceProtectionClaimDAO claimDAO;
    @Autowired
    OrderItemService orderItemService;
    @Autowired
    OrderService orderService;
    @Autowired
    OrderItemRefundDAO orderItemRefundDAO;
    @Autowired
    ProductDAO productDAO;

    /**
     * 用户提交保价申请。
     * 验证: 订单已支付, 在保价窗口内, 价格确实下降。
     *
     * @param orderItemId 订单项 ID
     * @param user        申请用户
     * @return 保价申请记录
     */
    @CacheEvict(allEntries = true)
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public PriceProtectionClaim submitClaim(int orderItemId, User user) {
        OrderItem oi = orderItemService.get(orderItemId);
        if (oi == null || oi.getOrder() == null) {
            throw new RuntimeException("订单项不存在");
        }

        // 验证快照价格存在
        if (oi.getSnapshotUnitPrice() <= 0) {
            throw new RuntimeException("该订单项无价格快照, 不支持保价");
        }

        Order order = orderService.get(oi.getOrder().getId());
        if (order == null) {
            throw new RuntimeException("订单不存在");
        }

        // 验证订单状态(必须已支付)
        String status = order.getStatus();
        if (OrderService.waitPay.equals(status) || OrderService.cancelled.equals(status)
                || OrderService.delete.equals(status)) {
            throw new RuntimeException("订单状态不允许保价申请: " + status);
        }

        // 验证用户归属
        if (order.getUser().getId() != user.getId()) {
            throw new RuntimeException("无权操作此订单");
        }

        // 验证保价窗口
        Date now = new Date();
        if (order.getPriceProtectionExpireDate() == null || now.after(order.getPriceProtectionExpireDate())) {
            throw new RuntimeException("保价窗口已过期");
        }

        // 获取当前价格
        Product product = productDAO.findOne(oi.getProduct().getId());
        float currentPrice = product.getPromotePrice() > 0 ? product.getPromotePrice() : product.getOriginalPrice();

        // 验证价格确实下降
        if (currentPrice >= oi.getSnapshotUnitPrice()) {
            throw new RuntimeException("当前价格未低于下单价格, 无法申请保价");
        }

        // 计算保价数量(扣除已退款数量)
        int alreadyRefunded = orderItemRefundDAO.sumRefundedQuantityByOrderItem(oi);
        int claimQuantity = oi.getNumber() - alreadyRefunded;
        if (claimQuantity <= 0) {
            throw new RuntimeException("该订单项已全部退款, 无法申请保价");
        }

        float priceDifference = oi.getSnapshotUnitPrice() - currentPrice;
        priceDifference = Math.round(priceDifference * 100f) / 100f;
        float totalClaim = Math.round(priceDifference * claimQuantity * 100f) / 100f;

        PriceProtectionClaim claim = new PriceProtectionClaim();
        claim.setOrderItem(oi);
        claim.setOrder(order);
        claim.setUser(user);
        claim.setSnapshotPrice(oi.getSnapshotUnitPrice());
        claim.setCurrentPrice(currentPrice);
        claim.setQuantity(claimQuantity);
        claim.setPriceDifference(priceDifference);
        claim.setTotalClaim(totalClaim);
        claim.setStatus(PriceProtectionClaim.PENDING);
        claim.setCreateDate(now);
        claimDAO.save(claim);

        return claim;
    }

    /**
     * 管理员审批通过保价申请。
     * 两阶段 CAS: PENDING → APPROVED → REFUNDED, 失败则回滚为 ROLLED_BACK。
     *
     * @param claimId 申请 ID
     * @param reason  审批原因
     * @return true=成功, false=已被处理
     */
    @CacheEvict(allEntries = true)
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public boolean approveClaim(int claimId, String reason) {
        Date now = new Date();

        // 第一阶段 CAS: PENDING → APPROVED
        int updated = claimDAO.updateStatusIf(claimId, PriceProtectionClaim.APPROVED, now, reason,
                PriceProtectionClaim.PENDING);
        if (updated == 0) {
            return false; // 已被其他操作处理
        }

        try {
            // 加载完整申请信息
            PriceProtectionClaim claim = claimDAO.findOne(claimId);
            Order order = orderService.get(claim.getOrder().getId());

            // 验证订单仍有效
            if (order == null || OrderService.cancelled.equals(order.getStatus())
                    || OrderService.delete.equals(order.getStatus())) {
                // 订单已取消, 回滚
                claimDAO.updateStatusIf(claimId, PriceProtectionClaim.ROLLED_BACK, now,
                        "订单已取消", PriceProtectionClaim.APPROVED);
                return false;
            }

            // 更新订单累计退款
            order.setTotalRefunded(order.getTotalRefunded() + claim.getTotalClaim());
            orderService.update(order);

            // 第二阶段 CAS: APPROVED → REFUNDED
            int finalUpdate = claimDAO.updateStatusIf(claimId, PriceProtectionClaim.REFUNDED, now, reason,
                    PriceProtectionClaim.APPROVED);
            if (finalUpdate == 0) {
                // 极端并发情况, 回滚订单退款
                order.setTotalRefunded(order.getTotalRefunded() - claim.getTotalClaim());
                orderService.update(order);
                return false;
            }

            return true;
        } catch (Exception e) {
            // 异常回滚为 ROLLED_BACK
            claimDAO.updateStatusIf(claimId, PriceProtectionClaim.ROLLED_BACK, now,
                    "处理异常: " + e.getMessage(), PriceProtectionClaim.APPROVED);
            throw e;
        }
    }

    /**
     * 管理员拒绝保价申请。
     *
     * @param claimId 申请 ID
     * @param reason  拒绝原因
     * @return true=成功, false=已被处理
     */
    @CacheEvict(allEntries = true)
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public boolean rejectClaim(int claimId, String reason) {
        int updated = claimDAO.updateStatusIf(claimId, PriceProtectionClaim.REJECTED, new Date(), reason,
                PriceProtectionClaim.PENDING);
        return updated > 0;
    }

    /**
     * 查询所有待处理的保价申请
     */
    public List<PriceProtectionClaim> listPendingClaims() {
        return claimDAO.findByStatus(PriceProtectionClaim.PENDING);
    }
}
