-- 데모: "누군가 인덱스를 지운 변경"을 재현한다.
ALTER TABLE orders DROP INDEX idx_orders_user_created;
ANALYZE TABLE orders;
