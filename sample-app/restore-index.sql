ALTER TABLE orders ADD INDEX idx_orders_user_created (user_id, created_at);
ANALYZE TABLE orders;
