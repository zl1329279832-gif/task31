package com.ozm.tmall.entity.service;

import com.ozm.tmall.entity.dao.PriceProtectionClaimDAO;
import com.ozm.tmall.entity.pojo.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheConfig;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * 保价服务: 价格快照管理、保价申请、审批、退款、失败回滚。
 *
 * 保价流程:
 * 1. 下单时保存价格快照 (snapshotUnitPrice) 到 OrderItem
 * 2. 支付后设定保价窗口 (priceProtectionExpireDate)
 * 3. 用户在窗口内申请保价: 比较快照价与当前价, 差额 = (snapshotPrice - currentPrice) * qty
 * 4. 审批通过 → 退款差额到用户; 审批拒绝 → 记录原因
 * 5. 审批失败回滚: 如果退款执行失败, 保价申请状态回滚为 PENDING
 */
@Service
@CacheConfig(cacheNames = "orders")
public class PriceProtectionService {

    /** 默认保价窗口: 7天 */
    public static final long DEFAULT_PROTECTION_WINDOW_MS = 7L * 24 * 60 * 60 * 1000;

    @Autowired
    PriceProtectionClaimDAO priceProtectionClaimDAO;
    @Autowired
    OrderService orderService;
    @Autowired
    OrderItemService orderItemService;
    @Autowired
    ProductService productService;

    // ==================== 价格快照 ====================

    /**
     * 为订单中的所有订单项创建价格快照。
     * 在 createOrderWithSettlement 成功后调用。
     */
    public void createPriceSnapshots(Order order, List<OrderItem> items) {
        for (OrderItem oi : items) {
            oi.setSnapshotUnitPrice(oi.getProduct().getPromotePrice());
            oi.setSnapshotOriginalUnitPrice(oi.getProduct().getOriginalPrice());
            orderItemService.update(oi);
        }
    }

    /**
     * 设置保价窗口截止时间 (支付成功后调用)。
     */
    public void setProtectionWindow(Order order, long windowMs) {
        order.setPriceProtectionExpireDate(new Date(System.currentTimeMillis() + windowMs));
        orderService.update(order);
    }

    // ==================== 保价申请 ====================

    /**
     * 用户申请保价。
     *
     * @param orderId     订单ID
     * @param orderItemId 订单项ID
     * @param user        申请用户
     * @return 保价申请记录 (含计算的差额)
     * @throws RuntimeException 如果不在保价窗口内、已退款、无价差
     */
    @CacheEvict(allEntries = true)
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public PriceProtectionClaim submitClaim(int orderId, int orderItemId, User user) {
        Order order = orderService.get(orderId);
        if (order == null) throw new RuntimeException("订单不存在");

        // 验证保价窗口
        if (order.getPriceProtectionExpireDate() == null ||
            new Date().after(order.getPriceProtectionExpireDate())) {
            throw new RuntimeException("保价窗口已过期");
        }

        // 验证订单已支付
        if (order.getPayDate() == null) {
            throw new RuntimeException("订单未支付, 不可申请保价");
        }

        OrderItem oi = orderItemService.get(orderItemId);
        if (oi == null || oi.getOrder() == null || oi.getOrder().getId() != orderId) {
            throw new RuntimeException("订单项不属于该订单");
        }

        // 验证用户
        if (oi.getUser() == null || oi.getUser().getId() != user.getId()) {
            throw new RuntimeException("无权为此订单项申请保价");
        }

        // 检查是否已有 pending 的申请
        List<PriceProtectionClaim> existing = priceProtectionClaimDAO
                .findByOrderItem_IdAndStatus(orderItemId, PriceProtectionClaim.PENDING);
        if (!existing.isEmpty()) {
            throw new RuntimeException("该订单项已有待审批的保价申请");
        }

        // 获取当前价格
        Product product = productService.get(oi.getProduct().getId());
        float currentPrice = product.getEffectivePrice();
        float snapshotPrice = oi.getSnapshotUnitPrice();

        // 计算差额: 快照价 > 当前价 才有保价
        float priceDiff = snapshotPrice - currentPrice;
        if (priceDiff <= 0) {
            throw new RuntimeException("当前价格未低于下单时价格, 无需保价");
        }

        // 可保价数量 = 购买数量 - 已退款数量
        int claimQty = oi.getNumber(); // 简化: 按全部数量保价

        float totalClaim = Math.round(priceDiff * claimQty * 100f) / 100f;

        // 创建保价申请
        PriceProtectionClaim claim = new PriceProtectionClaim();
        claim.setOrderItem(oi);
        claim.setOrder(order);
        claim.setUser(user);
        claim.setSnapshotPrice(snapshotPrice);
        claim.setCurrentPrice(currentPrice);
        claim.setQuantity(claimQty);
        claim.setPriceDifference(Math.round(priceDiff * 100f) / 100f);
        claim.setTotalClaim(totalClaim);
        claim.setStatus(PriceProtectionClaim.PENDING);
        claim.setCreateDate(new Date());
        priceProtectionClaimDAO.save(claim);

        return claim;
    }

    // ==================== 保价审批 ====================

    /**
     * 审批通过: 退还保价差额。
     * 如果退款执行失败, 回滚保价申请状态为 PENDING。
     *
     * @param claimId 保价申请ID
     * @param reason  审批备注
     * @return true = 退款成功
     */
    @CacheEvict(allEntries = true)
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public boolean approveClaim(int claimId, String reason) {
        PriceProtectionClaim claim = priceProtectionClaimDAO.findOne(claimId);
        if (claim == null) throw new RuntimeException("保价申请不存在");
        if (!PriceProtectionClaim.PENDING.equals(claim.getStatus())) {
            throw new RuntimeException("保价申请状态非 PENDING: " + claim.getStatus());
        }

        try {
            // 执行退款: 将差额加入订单已退款金额
            Order order = claim.getOrder();
            order.setTotalRefunded(order.getTotalRefunded() + claim.getTotalClaim());
            orderService.update(order);

            // 更新保价申请状态
            claim.setStatus(PriceProtectionClaim.REFUNDED);
            claim.setReason(reason);
            claim.setProcessDate(new Date());
            priceProtectionClaimDAO.save(claim);

            return true;
        } catch (Exception e) {
            // 回滚: 保持 PENDING 状态
            claim.setStatus(PriceProtectionClaim.PENDING);
            claim.setReason("审批执行失败: " + e.getMessage());
            priceProtectionClaimDAO.save(claim);
            throw e;
        }
    }

    /**
     * 审批拒绝。
     *
     * @param claimId 保价申请ID
     * @param reason  拒绝原因
     */
    @CacheEvict(allEntries = true)
    @Transactional(propagation = Propagation.REQUIRED, rollbackForClassName = "Exception")
    public void rejectClaim(int claimId, String reason) {
        PriceProtectionClaim claim = priceProtectionClaimDAO.findOne(claimId);
        if (claim == null) throw new RuntimeException("保价申请不存在");
        if (!PriceProtectionClaim.PENDING.equals(claim.getStatus())) {
            throw new RuntimeException("保价申请状态非 PENDING: " + claim.getStatus());
        }

        claim.setStatus(PriceProtectionClaim.REJECTED);
        claim.setReason(reason);
        claim.setProcessDate(new Date());
        priceProtectionClaimDAO.save(claim);
    }

    // ==================== 查询 ====================

    /**
     * 获取订单的所有保价申请
     */
    public List<PriceProtectionClaim> getClaimsByOrder(Order order) {
        return priceProtectionClaimDAO.findByOrder(order);
    }

    /**
     * 获取用户的所有保价申请
     */
    public List<PriceProtectionClaim> getClaimsByUser(User user) {
        return priceProtectionClaimDAO.findByUser(user);
    }

    /**
     * 计算指定订单项的保价差额预览 (不创建申请)。
     *
     * @return 差额 (0 表示无需保价)
     */
    public float calculateProtectionDifference(int orderItemId) {
        OrderItem oi = orderItemService.get(orderItemId);
        if (oi == null || oi.getSnapshotUnitPrice() <= 0) return 0;

        Product product = productService.get(oi.getProduct().getId());
        float currentPrice = product.getEffectivePrice();
        float diff = oi.getSnapshotUnitPrice() - currentPrice;
        return diff > 0 ? Math.round(diff * oi.getNumber() * 100f) / 100f : 0;
    }
}
