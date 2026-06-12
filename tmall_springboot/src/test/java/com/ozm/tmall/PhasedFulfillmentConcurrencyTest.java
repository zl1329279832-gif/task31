package com.ozm.tmall;

import com.ozm.tmall.entity.pojo.*;
import com.ozm.tmall.entity.service.OrderService;
import org.junit.Test;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * 分阶段履约并发安全测试: 发货与退款并发、保价审批并发、缓存一致性
 */
public class PhasedFulfillmentConcurrencyTest extends BaseTest {

    // ===== 测试 1: 发货与退款并发 =====

    /**
     * 2 线程同时对同一订单项执行发货和退款。
     * 验证: 不会出现数据不一致(乐观锁保护)。
     */
    @Test
    public void testConcurrentShipAndRefund() throws Exception {
        Category cat = createCategory("并发发退分类");
        Product p = createProduct(cat, "并发发退商品", 100f, 50);
        User user = createUser("concShipRefundUser");

        Order order = createPaidOrder(user, p, 5);

        List<OrderItem> items = orderItemService.listByOrder(order);
        int oiId = items.get(0).getId();

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(2);

        AtomicBoolean shipOk = new AtomicBoolean(false);
        AtomicBoolean refundOk = new AtomicBoolean(false);

        // 线程 1: 发货 3 件
        executor.submit(() -> {
            try {
                startLatch.await();
                Map<Integer, Integer> shipment = new HashMap<>();
                shipment.put(oiId, 3);
                fulfillmentService.shipBatch(order.getId(), shipment);
                shipOk.set(true);
            } catch (Exception e) {
                shipOk.set(false);
            } finally {
                doneLatch.countDown();
            }
        });

        // 线程 2: 退款 2 件
        executor.submit(() -> {
            try {
                startLatch.await();
                refundService.processPartialRefund(oiId, 2, "并发退款");
                refundOk.set(true);
            } catch (Exception e) {
                refundOk.set(false);
            } finally {
                doneLatch.countDown();
            }
        });

        startLatch.countDown();
        doneLatch.await(10, TimeUnit.SECONDS);
        executor.shutdown();

        // 至少一个应成功, 验证数据一致性
        assertTrue("至少一个操作应成功", shipOk.get() || refundOk.get());

        // 验证库存一致性: 无论哪个成功, 最终 stock 应合理
        Product updatedProduct = productDAO.findOne(p.getId());
        assertTrue("库存应在合理范围", updatedProduct.getStock() >= 45 && updatedProduct.getStock() <= 47);

        cleanupRedis(p, order.getOrderCode());
    }

    // ===== 测试 2: 保价审批并发(仅一个成功) =====

    /**
     * 2 线程同时审批同一个保价申请。
     * 验证: 仅 1 个成功(CAS 保护)。
     */
    @Test
    public void testConcurrentPriceProtectionApproval() throws Exception {
        Category cat = createCategory("并发审批分类");
        Product p = createProduct(cat, "并发审批商品", 100f, 50);
        User user = createUser("concApproveUser");

        Order order = createPaidOrder(user, p, 3);

        // 降价
        p.setPromotePrice(80f);
        productDAO.save(p);

        List<OrderItem> items = orderItemService.listByOrder(order);
        PriceProtectionClaim claim = priceProtectionService.submitClaim(items.get(0).getId(), user);

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(2);

        AtomicInteger successCount = new AtomicInteger(0);

        for (int i = 0; i < 2; i++) {
            final int idx = i;
            executor.submit(() -> {
                try {
                    startLatch.await();
                    boolean ok = priceProtectionService.approveClaim(claim.getId(), "审批" + idx);
                    if (ok) successCount.incrementAndGet();
                } catch (Exception e) {
                    // 异常不计为成功
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        doneLatch.await(10, TimeUnit.SECONDS);
        executor.shutdown();

        // 仅一个成功
        assertEquals("并发审批应只有1个成功", 1, successCount.get());

        // 验证订单退款只计一次
        Order updatedOrder = orderService.get(order.getId());
        float expectedClaim = claim.getTotalClaim();
        assertEquals("退款金额应只计一次", expectedClaim, updatedOrder.getTotalRefunded(), 0.01f);

        cleanupRedis(p, order.getOrderCode());
    }

    // ===== 测试 3: 缓存一致性 — 退款后再次查询 =====

    /**
     * 退款操作后, 验证缓存已被正确清除, 再次查询得到最新数据。
     */
    @Test
    public void testCacheConsistencyAfterPartialRefund() {
        Category cat = createCategory("缓存一致分类");
        Product p = createProduct(cat, "缓存一致商品", 100f, 50);
        User user = createUser("cacheUser");

        Order order = createPaidOrder(user, p, 4);

        // 首次查询(触发缓存)
        Order cachedOrder = orderService.get(order.getId());
        assertEquals(0f, cachedOrder.getTotalRefunded(), 0.01f);

        // 执行退款
        List<OrderItem> items = orderItemService.listByOrder(order);
        refundService.processPartialRefund(items.get(0).getId(), 2, "缓存测试");

        // 再次查询 — 应获取到更新后的值(@CacheEvict 应已生效)
        Order freshOrder = orderService.get(order.getId());
        assertTrue("退款后 totalRefunded 应 > 0", freshOrder.getTotalRefunded() > 0);

        // 验证订单项也正确
        List<OrderItem> freshItems = orderItemService.listByOrder(freshOrder);
        assertNotNull(freshItems);
        assertFalse(freshItems.isEmpty());

        cleanupRedis(p, order.getOrderCode());
    }
}
