package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.sandbox.RewriteCheck;
import com.querysentinel.sandbox.RewriteCheck.Result;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 지금 데이터에는 없는 경계값과 NULL에서만 달라지는 재작성을 찾는지 확인한다. */
class RewriteCheckTests {

	@BeforeEach
	void createTables() throws Exception {
		MySqlContainers.rootSql("""
				DROP DATABASE IF EXISTS rewrite_check; CREATE DATABASE rewrite_check; USE rewrite_check;
				CREATE TABLE users (id BIGINT PRIMARY KEY, name VARCHAR(20) NOT NULL);
				CREATE TABLE orders (id BIGINT PRIMARY KEY, user_id BIGINT NULL, paid_at DATETIME NULL, logged_at DATETIME(6) NULL, amount INT NOT NULL,
				  doubled INT AS (amount * 2), code VARCHAR(20) NOT NULL);
				INSERT INTO users WITH RECURSIVE n AS (SELECT 1 i UNION ALL SELECT i + 1 FROM n WHERE i < 300) SELECT i, 'kim' FROM n;
				INSERT INTO orders (id, user_id, paid_at, logged_at, amount, code) SELECT id, 1, '2026-06-01', '2026-06-01', 10, 'A' FROM users;""");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SAME      | SELECT id FROM orders WHERE COALESCE(paid_at, '1970-01-01') >= '2026-05-01'  | SELECT id FROM orders WHERE paid_at >= '2026-05-01'
			DIFFERENT | SELECT id FROM orders WHERE COALESCE(paid_at, '1970-01-01') >= '2026-05-01'  | SELECT id FROM orders WHERE paid_at >= '2026-05-01' OR paid_at IS NULL
			DIFFERENT | SELECT id FROM orders WHERE COALESCE(paid_at, '2030-01-01') >= '2026-05-01'  | SELECT id FROM orders WHERE paid_at >= '2026-05-01'
			SAME      | SELECT id FROM orders WHERE DATE(paid_at) = '2026-06-01'                     | SELECT id FROM orders WHERE paid_at >= '2026-06-01' AND paid_at < '2026-06-02'
			DIFFERENT | SELECT id FROM orders WHERE DATE(paid_at) = '2026-06-01'                     | SELECT id FROM orders WHERE paid_at BETWEEN '2026-06-01' AND '2026-06-02'
			SAME      | SELECT id FROM orders WHERE DATE(paid_at) = '2026-06-01'                     | SELECT id FROM orders WHERE paid_at BETWEEN '2026-06-01 00:00:00' AND '2026-06-01 23:59:59'
			DIFFERENT | SELECT id FROM orders WHERE DATE(logged_at) = '2026-06-01'                   | SELECT id FROM orders WHERE logged_at BETWEEN '2026-06-01 00:00:00' AND '2026-06-01 23:59:59'
			SAME      | SELECT id FROM orders WHERE DATE(logged_at) = '2026-06-01'                   | SELECT id FROM orders WHERE logged_at >= '2026-06-01' AND logged_at < '2026-06-02'
			DIFFERENT | SELECT id FROM orders WHERE amount > 5                                       | SELECT id FROM orders WHERE amount >= 5
			DIFFERENT | SELECT id FROM users WHERE id NOT IN (SELECT user_id FROM orders)            | SELECT u.id FROM users u WHERE NOT EXISTS (SELECT 1 FROM orders o WHERE o.user_id = u.id)
			SAME      | SELECT id FROM orders WHERE code = 12                                        | SELECT id FROM orders WHERE code = '12'
			DIFFERENT | SELECT id FROM orders WHERE code = 12                                        | SELECT id FROM orders WHERE code = '13'
			DIFFERENT | SELECT id FROM orders WHERE SHA2(code, 256) = SHA2('AB12', 256)              | SELECT id FROM orders WHERE code = 'AB12'
			SAME      | SELECT id FROM orders WHERE code COLLATE utf8mb4_bin = 'AB12'                | SELECT id FROM orders WHERE code = 'AB12' COLLATE utf8mb4_bin
			SAME      | SELECT id FROM orders WHERE code COLLATE utf8mb4_bin = 'Ab@mail.test'        | SELECT id FROM orders WHERE code = 'Ab@mail.test' AND code COLLATE utf8mb4_bin = 'Ab@mail.test'
			SAME      | SELECT id FROM orders WHERE LEFT(code, 2) = 'AB'                             | SELECT id FROM orders WHERE code LIKE 'AB%'
			DIFFERENT | SELECT id FROM orders WHERE id < (SELECT MAX(id) FROM orders LIMIT 1)        | SELECT id FROM orders
			DIFFERENT | SELECT MAX(amount) FROM orders | SELECT MAX(amount) FROM (SELECT amount FROM orders LIMIT 10000) t
			UNKNOWN   | SELECT x.id FROM (SELECT id, ROW_NUMBER() OVER (ORDER BY id) AS n FROM orders) x WHERE x.n <= 10 | SELECT id FROM orders ORDER BY paid_at LIMIT 10
			SAME      | SELECT x.id FROM (SELECT id, ROW_NUMBER() OVER (ORDER BY id) AS n FROM orders) x WHERE x.n <= 10 | SELECT id FROM orders ORDER BY id LIMIT 10
			DIFFERENT | SELECT x.id FROM (SELECT id, ROW_NUMBER() OVER (ORDER BY id DESC) AS n FROM orders) x WHERE x.n <= 25 | SELECT id FROM orders WHERE id >= (SELECT id FROM orders ORDER BY id DESC LIMIT 1 OFFSET 24)
			DIFFERENT | SELECT o.id FROM orders o JOIN users u ON u.id = o.user_id WHERE o.amount = 10 | SELECT o.id FROM users u JOIN orders o ON u.id = o.user_id WHERE o.amount = 10 AND o.id BETWEEN 1 AND 900000
			DIFFERENT | SELECT id FROM orders | (SELECT id FROM orders WHERE id < 100000)
			SAME      | SELECT o.id FROM orders o JOIN users u ON u.id = o.user_id WHERE u.id = 5 | SELECT o.id FROM orders o JOIN users u ON u.id = o.user_id WHERE u.id = 5 AND o.user_id = 5
			SAME      | SELECT MAX(paid_at) FROM orders | SELECT (SELECT paid_at FROM orders ORDER BY paid_at DESC LIMIT 1)
			UNKNOWN   | SELECT id FROM orders ORDER BY RAND() LIMIT 3 | SELECT id FROM orders ORDER BY RAND() LIMIT 3
			DIFFERENT | SELECT paid_at FROM orders ORDER BY paid_at DESC LIMIT 3 | SELECT paid_at FROM orders WHERE paid_at >= (SELECT MAX(paid_at) - INTERVAL 10 DAY FROM orders) ORDER BY paid_at DESC LIMIT 3
			""")
	void edgesAreCompared(Result expected, String original, String rewritten) throws Exception {
		try (Connection connection = DriverManager.getConnection(
				"jdbc:mysql://" + MySqlContainers.sandboxHost() + ":" + MySqlContainers.sandboxPort() + "/rewrite_check?allowPublicKeyRetrieval=true&useSSL=false",
				"root", "root")) {
			assertThat(RewriteCheck.compare(connection, "rewrite_check", List.of("users", "orders"), original, rewritten, 30)).isEqualTo(expected);
		}
	}

}
