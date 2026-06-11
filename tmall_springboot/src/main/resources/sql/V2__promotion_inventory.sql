-- ============================================================
-- V2: 组合促销与库存预占结算 DDL
-- ============================================================

-- 促销表: 满减 / 限时折扣 / 会员折扣
CREATE TABLE IF NOT EXISTS promotion (
    id              INT(11) NOT NULL AUTO_INCREMENT,
    name            VARCHAR(255) NOT NULL COMMENT '促销名称',
    type            VARCHAR(50)  NOT NULL COMMENT 'FULL_REDUCTION | TIME_LIMITED | MEMBER_DISCOUNT',
    thresholdAmount FLOAT DEFAULT NULL COMMENT '满减门槛金额',
    discountAmount  FLOAT DEFAULT NULL COMMENT '满减优惠金额',
    discountRate    FLOAT DEFAULT NULL COMMENT '折扣率(0~1)',
    startTime       DATETIME NOT NULL,
    endTime         DATETIME NOT NULL,
    enabled         TINYINT(1) DEFAULT 1,
    createDate      DATETIME DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8;

-- 促销-商品关联表
CREATE TABLE IF NOT EXISTS promotion_product (
    id           INT(11) NOT NULL AUTO_INCREMENT,
    promotionId  INT(11) NOT NULL,
    productId    INT(11) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_pp_promotion FOREIGN KEY (promotionId) REFERENCES promotion(id),
    CONSTRAINT fk_pp_product   FOREIGN KEY (productId)  REFERENCES product(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8;

-- 优惠券模板表: 分类券 / 单品券
CREATE TABLE IF NOT EXISTS coupon (
    id              INT(11) NOT NULL AUTO_INCREMENT,
    name            VARCHAR(255) NOT NULL COMMENT '优惠券名称',
    type            VARCHAR(50)  NOT NULL COMMENT 'CATEGORY_COUPON | PRODUCT_COUPON',
    categoryId      INT(11) DEFAULT NULL COMMENT '分类券绑定的分类',
    productId       INT(11) DEFAULT NULL COMMENT '单品券绑定的商品',
    thresholdAmount FLOAT DEFAULT NULL COMMENT '满减门槛',
    discountAmount  FLOAT DEFAULT NULL COMMENT '减免金额',
    discountRate    FLOAT DEFAULT NULL COMMENT '折扣率',
    totalCount      INT(11) DEFAULT NULL COMMENT '发行总量, NULL=不限',
    remainCount     INT(11) DEFAULT NULL COMMENT '剩余可领数量',
    startTime       DATETIME NOT NULL,
    endTime         DATETIME NOT NULL,
    enabled         TINYINT(1) DEFAULT 1,
    createDate      DATETIME DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT fk_coupon_category FOREIGN KEY (categoryId) REFERENCES category(id),
    CONSTRAINT fk_coupon_product  FOREIGN KEY (productId)  REFERENCES product(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8;

-- 用户-优惠券领取记录表
CREATE TABLE IF NOT EXISTS user_coupon (
    id          INT(11) NOT NULL AUTO_INCREMENT,
    uid         INT(11) NOT NULL,
    couponId    INT(11) NOT NULL,
    status      VARCHAR(50) NOT NULL DEFAULT 'UNUSED' COMMENT 'UNUSED | USED | EXPIRED | LOCKED',
    orderCode   VARCHAR(255) DEFAULT NULL COMMENT '使用后关联的订单号',
    useDate     DATETIME DEFAULT NULL,
    createDate  DATETIME DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT fk_uc_user   FOREIGN KEY (uid)      REFERENCES user(id),
    CONSTRAINT fk_uc_coupon FOREIGN KEY (couponId)  REFERENCES coupon(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8;

-- 订单项优惠明细表
CREATE TABLE IF NOT EXISTS order_item_discount (
    id              INT(11) NOT NULL AUTO_INCREMENT,
    orderItemId     INT(11) NOT NULL,
    promotionType   VARCHAR(50) NOT NULL COMMENT 'FULL_REDUCTION|TIME_LIMITED|CATEGORY_COUPON|PRODUCT_COUPON|MEMBER_DISCOUNT',
    promotionId     INT(11) DEFAULT NULL COMMENT '关联的promotion/coupon id',
    discountAmount  FLOAT NOT NULL COMMENT '本项优惠在该订单项上分摊的金额',
    PRIMARY KEY (id),
    CONSTRAINT fk_oid_orderitem FOREIGN KEY (orderItemId) REFERENCES orderitem(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8;

-- 限购规则表
CREATE TABLE IF NOT EXISTS purchase_limit (
    id          INT(11) NOT NULL AUTO_INCREMENT,
    productId   INT(11) NOT NULL,
    maxQuantity INT(11) NOT NULL COMMENT '每用户最多可购买数量',
    enabled     TINYINT(1) DEFAULT 1,
    PRIMARY KEY (id),
    CONSTRAINT fk_pl_product FOREIGN KEY (productId) REFERENCES product(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8;

-- ============================================================
-- ALTER TABLE for existing tables
-- ============================================================
ALTER TABLE order_ ADD COLUMN totalDiscount FLOAT DEFAULT 0 COMMENT '总优惠金额';
ALTER TABLE order_ ADD COLUMN actualPayment FLOAT DEFAULT 0 COMMENT '实付金额';
ALTER TABLE order_ ADD COLUMN paymentIdempotentKey VARCHAR(255) DEFAULT NULL COMMENT '支付幂等键';

ALTER TABLE orderitem ADD COLUMN originalSubtotal FLOAT DEFAULT 0 COMMENT '原价小计';
ALTER TABLE orderitem ADD COLUMN totalDiscount FLOAT DEFAULT 0 COMMENT '该订单项总优惠';
ALTER TABLE orderitem ADD COLUMN actualPayment FLOAT DEFAULT 0 COMMENT '该订单项实付';
ALTER TABLE orderitem ADD COLUMN reservedStock INT(11) DEFAULT 0 COMMENT '预占库存数量';
