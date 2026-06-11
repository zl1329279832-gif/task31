-- V3: 并发安全修复
-- 为 orderitem 添加乐观锁版本字段, 防止购物车并发 lost-update
ALTER TABLE orderitem ADD COLUMN version INT NOT NULL DEFAULT 0;
