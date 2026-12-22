-- 난수를 쓰지 않아 언제 만들어도 같은 데이터가 나온다.
SET SESSION cte_max_recursion_depth = 1000000;

INSERT INTO users (id, email, name, created_at)
WITH RECURSIVE n AS (SELECT 1 AS i UNION ALL SELECT i + 1 FROM n WHERE i < 20000)
SELECT i, CONCAT('user', i, '@example.com'), CONCAT('사용자', i),
       '2025-01-01' + INTERVAL (i * 37 % 500000) MINUTE FROM n;

INSERT INTO products (id, name, category, price)
WITH RECURSIVE n AS (SELECT 1 AS i UNION ALL SELECT i + 1 FROM n WHERE i < 2000)
SELECT i, CONCAT('상품 ', i), ELT(1 + i % 8, 'book', 'food', 'toy', 'home', 'beauty', 'sport', 'music', 'office'),
       1000 + (i * 7919 % 90000) FROM n;

INSERT INTO orders (id, order_no, user_id, status, total_amount, created_at)
WITH RECURSIVE n AS (SELECT 1 AS i UNION ALL SELECT i + 1 FROM n WHERE i < 200000)
SELECT i, CAST(20260000000 + i AS CHAR), 1 + (i * 7919 % 20000),
       ELT(1 + (i * 31 % 100 >= 5) + (i * 31 % 100 >= 90), 'PENDING', 'PAID', 'CANCELLED'),
       1000 + (i * 104729 % 500000), '2026-01-01' + INTERVAL (i * 2 + i % 7) MINUTE FROM n;

INSERT INTO order_items (id, order_id, product_id, quantity, unit_price)
WITH RECURSIVE n AS (SELECT 1 AS i UNION ALL SELECT i + 1 FROM n WHERE i < 400000)
SELECT i, 1 + (i - 1) DIV 2, 1 + (i * 6151 % 2000), 1 + i % 5, 1000 + (i * 7919 % 90000) FROM n;

ANALYZE TABLE users, products, orders, order_items;
