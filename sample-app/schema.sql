CREATE TABLE users (
  id         BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  email      VARCHAR(100) NOT NULL,
  name       VARCHAR(50)  NOT NULL,
  created_at DATETIME     NOT NULL,
  KEY idx_users_email (email)
);

CREATE TABLE products (
  id       BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  name     VARCHAR(100)  NOT NULL,
  category VARCHAR(30)   NOT NULL,
  price    DECIMAL(10,2) NOT NULL,
  KEY idx_products_category (category)
);

CREATE TABLE orders (
  id           BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  order_no     VARCHAR(20)   NOT NULL,
  user_id      BIGINT        NOT NULL,
  status       VARCHAR(20)   NOT NULL,
  total_amount DECIMAL(12,2) NOT NULL,
  created_at   DATETIME      NOT NULL,
  KEY idx_orders_order_no (order_no),
  KEY idx_orders_user_created (user_id, created_at),
  KEY idx_orders_created (created_at)
);

CREATE TABLE order_items (
  id         BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  order_id   BIGINT        NOT NULL,
  product_id BIGINT        NOT NULL,
  quantity   INT           NOT NULL,
  unit_price DECIMAL(10,2) NOT NULL,
  KEY idx_order_items_order (order_id),
  KEY idx_order_items_order_product (order_id, product_id)
);
