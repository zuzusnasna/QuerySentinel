package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.sandbox.RewriteCheck;
import com.querysentinel.sandbox.RewriteCheck.Result;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

	/** 원래 쿼리가 부르는 함수가 비교용 행에서만 쓰기를 할 수 있다. 읽기 전용이라 막혀야 한다. */
	@Test
	void queriesCannotWriteWhileBeingCompared() throws Exception {
		try (Connection connection = open(); Statement statement = connection.createStatement()) {
			statement.execute("CREATE TABLE written (id INT)");
			statement.execute("CREATE FUNCTION touch(x DATETIME) RETURNS INT DETERMINISTIC MODIFIES SQL DATA "
					+ "BEGIN IF x IS NULL THEN INSERT INTO written VALUES (1); END IF; RETURN 1; END");
			String sql = "SELECT id FROM orders WHERE touch(paid_at) = 1";

			assertThat(RewriteCheck.compare(connection, "rewrite_check", List.of("users", "orders"), sql, sql, 30)).isEqualTo(Result.UNKNOWN);

			try (ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM written")) {
				rs.next();
				assertThat(rs.getInt(1)).isZero();
			}
			assertThat(connection.isReadOnly()).isFalse();
		}
	}

	/** 대소문자를 가리지 않는 컬럼으로 묶으면 그룹의 대표 글자가 읽는 순서에 따라 바뀐다. 그 차이는 다른 결과가 아니다. */
	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SAME      | SELECT channel, COUNT(*) FROM entries WHERE DATE_FORMAT(booked_at, '%Y-%m') = '2026-06' GROUP BY channel ORDER BY channel | SELECT channel, COUNT(*) FROM entries WHERE booked_at >= '2026-06-01 00:00:00' AND booked_at < '2026-07-01 00:00:00' GROUP BY channel ORDER BY channel
			DIFFERENT | SELECT channel, COUNT(*) FROM entries WHERE DATE_FORMAT(booked_at, '%Y-%m') = '2026-06' GROUP BY channel ORDER BY channel | SELECT channel, COUNT(*) FROM entries WHERE booked_at >= '2026-06-01 00:00:00' AND booked_at <= '2026-07-01 00:00:00' GROUP BY channel ORDER BY channel
			""")
	void groupedTextIsNotJudgedByReadOrder(Result expected, String original, String rewritten) throws Exception {
		MySqlContainers.rootSql("""
				USE rewrite_check;
				CREATE TABLE entries (id BIGINT PRIMARY KEY, channel VARCHAR(8) NOT NULL, booked_at DATETIME(3) NOT NULL, KEY idx_booked (booked_at));
				INSERT INTO entries SELECT id, 'WEB', '2026-06-15' FROM users;""");
		try (Connection connection = open()) {
			assertThat(RewriteCheck.compare(connection, "rewrite_check", List.of("entries"), original, rewritten, 30)).isEqualTo(expected);
		}
	}

	@Test
	void selfJoinWithArithmeticRemovedIsSame() throws Exception {
		MySqlContainers.rootSql("""
				USE rewrite_check;
				CREATE TABLE application (id BIGINT AUTO_INCREMENT PRIMARY KEY, posting_id BIGINT NOT NULL, applicant_id BIGINT NOT NULL,
				  KEY idx_application_posting (posting_id), KEY idx_application_applicant (applicant_id));
				INSERT INTO application (posting_id, applicant_id) SELECT 1, id FROM users;""");
		String from = "SELECT a.id, b.id FROM application a JOIN application b ON b.applicant_id = a.applicant_id AND b.posting_id = a.posting_id AND b.id > a.id ";

		try (Connection connection = open()) {
			assertThat(RewriteCheck.compare(connection, "rewrite_check", List.of("application"), from + "WHERE a.posting_id+0=1 ORDER BY a.id, b.id",
					from + "WHERE a.posting_id = 1 ORDER BY a.id, b.id", 30)).isNotEqualTo(Result.DIFFERENT);
		}
	}

	private static Connection open() throws Exception {
		return DriverManager.getConnection(
				"jdbc:mysql://" + MySqlContainers.sandboxHost() + ":" + MySqlContainers.sandboxPort() + "/rewrite_check?allowPublicKeyRetrieval=true&useSSL=false",
				"root", "root");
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
			SAME      | SELECT id FROM orders WHERE CONCAT(code, '-', amount) LIKE 'A-%'           | SELECT id FROM orders WHERE code LIKE 'A%' AND CONCAT(code, '-', amount) LIKE 'A-%'
			DIFFERENT | SELECT id FROM orders WHERE CONCAT(code, '-', amount) LIKE 'A-%'           | SELECT id FROM orders WHERE user_id LIKE 'A%' AND CONCAT(code, '-', amount) LIKE 'A-%'
			DIFFERENT | SELECT id FROM orders WHERE CONCAT(code, amount) LIKE 'A1%'                | SELECT id FROM orders WHERE code LIKE 'A1%' AND CONCAT(code, amount) LIKE 'A1%'
			SAME      | SELECT DATE(paid_at) AS g, COUNT(*) FROM orders GROUP BY DATE(paid_at) HAVING g = '2026-06-01' | SELECT DATE(paid_at) AS g, COUNT(*) FROM orders WHERE paid_at >= '2026-06-01 00:00:00' AND paid_at < '2026-06-02 00:00:00' GROUP BY DATE(paid_at)
			DIFFERENT | SELECT user_id, COUNT(*) FROM orders GROUP BY user_id HAVING user_id = 1   | SELECT user_id, COUNT(*) FROM orders WHERE id BETWEEN 1 AND 900000 GROUP BY user_id HAVING user_id = 1
			UNKNOWN   | SELECT id FROM orders ORDER BY RAND() LIMIT 3 | SELECT id FROM orders ORDER BY RAND() LIMIT 3
			DIFFERENT | SELECT paid_at FROM orders ORDER BY paid_at DESC LIMIT 3 | SELECT paid_at FROM orders WHERE paid_at >= (SELECT MAX(paid_at) - INTERVAL 10 DAY FROM orders) ORDER BY paid_at DESC LIMIT 3
			""")
	void edgesAreCompared(Result expected, String original, String rewritten) throws Exception {
		try (Connection connection = open()) {
			assertThat(RewriteCheck.compare(connection, "rewrite_check", List.of("users", "orders"), original, rewritten, 30)).isEqualTo(expected);
		}
	}

}
