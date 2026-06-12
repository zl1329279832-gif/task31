-- ============================================================
-- V4: 分阶段履约与优惠保价 DDL
-- ============================================================

-- 为 orderitem 添加履约状态与分批发货字段
ALTER TABLE orderitem ADD COLUMN fulfillmentStatus VARCHAR(50) DEFAULT 'PENDING'
    COMMENT 'PENDING | PARTIALLY_SHIPPED | SHIPPED | CANCELLED | REFUNDED';
ALTER TABLE orderitem ADD COLUMN shippedQuantity INT(11) DEFAULT 0
    COMMENT '已发货数量';

-- 为 orderitem 添加价格快照字段 (下单时的价格冻结)
ALTER TABLE orderitem ADD COLUMN snapshotUnitPrice FLOAT DEFAULT 0
    COMMENT '下单时商品 promotePrice 快照';
ALTER TABLE orderitem ADD COLUMN snapshotOriginalUnitPrice FLOAT DEFAULT 0
    COMMENT '下单时商品 originalPrice 快照';

-- 为 order_ 添加保价相关字段
ALTER TABLE order_ ADD COLUMN priceProtectionExpireDate DATETIME DEFAULT NULL
    COMMENT '保价窗口截止时间';
ALTER TABLE order_ ADD COLUMN totalRefunded FLOAT DEFAULT 0
    COMMENT '累计已退款金额(含保价差额)';

-- 价格保价申请表
CREATE TABLE IF NOT EXISTS price_protection_claim (
    id              INT(11) NOT NULL AUTO_INCREMENT,
    orderItemId     INT(11) NOT NULL COMMENT '申请保价的订单项',
    orderId         INT(11) NOT NULL COMMENT '所属订单',
    uid             INT(11) NOT NULL COMMENT '申请用户',
    snapshotPrice   FLOAT NOT NULL COMMENT '下单时快照单价',
    currentPrice    FLOAT NOT NULL COMMENT '申请时当前单价',
    quantity        INT(11) NOT NULL COMMENT '保价数量',
    priceDifference FLOAT NOT NULL COMMENT '单价差额',
    totalClaim      FLOAT NOT NULL COMMENT '总保价金额 = priceDifference * quantity',
    status          VARCHAR(50) NOT NULL DEFAULT 'PENDING'
        COMMENT 'PENDING | APPROVED | REJECTED | REFUNDED | ROLLED_BACK',
    reason          VARCHAR(500) DEFAULT NULL COMMENT '审批原因/拒绝原因',
    createDate      DATETIME DEFAULT CURRENT_TIMESTAMP,
    processDate     DATETIME DEFAULT NULL COMMENT '审批/处理时间',
    PRIMARY KEY (id),
    CONSTRAINT fk_ppc_orderitem FOREIGN KEY (orderItemId) REFERENCES orderitem(id),
    CONSTRAINT fk_ppc_order     FOREIGN KEY (orderId)    REFERENCES order_(id),
    CONSTRAINT fk_ppc_user      FOREIGN KEY (uid)        REFERENCES user(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8;

-- 订单项退款记录表 (部分退款)
CREATE TABLE IF NOT EXISTS order_item_refund (
    id              INT(11) NOT NULL AUTO_INCREMENT,
    orderItemId     INT(11) NOT NULL,
    orderId         INT(11) NOT NULL,
    refundQuantity  INT(11) NOT NULL COMMENT '退款数量',
    refundAmount    FLOAT NOT NULL COMMENT '退款金额',
    releasedStock   INT(11) DEFAULT 0 COMMENT '释放的库存数量',
    restoredCouponId INT(11) DEFAULT NULL COMMENT '回补的优惠券ID(快照)',
    couponRestoreAmount FLOAT DEFAULT 0 COMMENT '优惠券回补金额',
    status          VARCHAR(50) NOT NULL DEFAULT 'PENDING'
        COMMENT 'PENDING | COMPLETED | FAILED',
    reason          VARCHAR(500) DEFAULT NULL,
    createDate      DATETIME DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT fk_oir_orderitem FOREIGN KEY (orderItemId) REFERENCES orderitem(id),
    CONSTRAINT fk_oir_order     FOREIGN KEY (orderId)    REFERENCES order_(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8;
