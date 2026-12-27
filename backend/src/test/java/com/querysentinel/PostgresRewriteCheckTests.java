package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.common.Engine;
import com.querysentinel.sandbox.RewriteCheck;
import com.querysentinel.sandbox.RewriteCheck.Result;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/** PostgreSQL에서도 지금 데이터에는 없는 경계값과 NULL에서만 달라지는 재작성을 찾는지 확인한다. */
class PostgresRewriteCheckTests {

	private static final GenericContainer<?> POSTGRES = new GenericContainer<>("postgres:16-alpine").withExposedPorts(5432)
		.withEnv("POSTGRES_PASSWORD", "root")
		.waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*", 2));

	@BeforeAll
	static void start() {
		POSTGRES.start();
	}

	@BeforeEach
	void createTables() throws Exception {
		try (Connection connection = open(); Statement statement = connection.createStatement()) {
			statement.execute("""
					DROP SCHEMA IF EXISTS edge CASCADE; CREATE SCHEMA edge; SET search_path = edge;
					CREATE TYPE edge.state AS ENUM ('open', 'done');
					CREATE TABLE users (id uuid PRIMARY KEY, name varchar(4) NOT NULL);
					CREATE TABLE orders (id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, user_id uuid, paid_at timestamptz, on_day date, small smallint,
					  price numeric(5, 2), amount int NOT NULL CHECK (amount > 0), doubled int GENERATED ALWAYS AS (amount * 2) STORED, code text NOT NULL,
					  flag boolean NOT NULL, state edge.state NOT NULL, tags text[], meta jsonb);
					INSERT INTO users SELECT md5(i::text)::uuid, 'kim' FROM generate_series(1, 300) i;
					INSERT INTO orders (user_id, paid_at, on_day, small, price, amount, code, flag, state, tags, meta)
					  SELECT md5('1')::uuid, '2026-06-01', '2026-06-01', 1, 1, 10, 'A', true, 'open', '{a}', '{"a": 1}' FROM generate_series(1, 300);""");
		}
	}

	/** 원래 쿼리가 부르는 함수가 비교용 행에서만 쓰기를 할 수 있다. 읽기 전용이라 막혀야 한다. */
	@Test
	void queriesCannotWriteWhileBeingCompared() throws Exception {
		try (Connection connection = open(); Statement statement = connection.createStatement()) {
			statement.execute("SET search_path = edge");
			statement.execute("CREATE TABLE written (id int)");
			statement.execute("CREATE FUNCTION touch(x timestamptz) RETURNS int LANGUAGE plpgsql AS "
					+ "'BEGIN IF x IS NULL THEN INSERT INTO edge.written VALUES (1); END IF; RETURN 1; END'");
			String sql = "SELECT id FROM orders WHERE touch(paid_at) = 1";

			assertThat(RewriteCheck.compare(connection, "edge", List.of("users", "orders"), sql, sql, 30)).isEqualTo(Result.UNKNOWN);

			try (ResultSet rs = statement.executeQuery("SELECT count(*) FROM written")) {
				rs.next();
				assertThat(rs.getInt(1)).isZero();
			}
			assertThat(connection.isReadOnly()).isFalse();
			assertThat(connection.getAutoCommit()).isTrue();
		}
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SAME      | SELECT id FROM orders WHERE COALESCE(paid_at, '1970-01-01') >= '2026-05-01'  | SELECT id FROM orders WHERE paid_at >= '2026-05-01'
			DIFFERENT | SELECT id FROM orders WHERE COALESCE(paid_at, '2030-01-01') >= '2026-05-01'  | SELECT id FROM orders WHERE paid_at >= '2026-05-01'
			SAME      | SELECT id FROM orders WHERE date_trunc('day', paid_at) = '2026-06-01'        | SELECT id FROM orders WHERE paid_at >= '2026-06-01' AND paid_at < '2026-06-02'
			DIFFERENT | SELECT id FROM orders WHERE date_trunc('day', paid_at) = '2026-06-01'        | SELECT id FROM orders WHERE paid_at BETWEEN '2026-06-01' AND '2026-06-02'
			DIFFERENT | SELECT id FROM orders WHERE paid_at::date = '2026-06-01'                     | SELECT id FROM orders WHERE paid_at BETWEEN '2026-06-01 00:00:00' AND '2026-06-01 23:59:59'
			SAME      | SELECT id FROM orders WHERE now() - paid_at < INTERVAL '7 days'              | SELECT id FROM orders WHERE paid_at > now() - INTERVAL '7 days'
			DIFFERENT | SELECT id FROM orders WHERE now() - paid_at < INTERVAL '7 days'              | SELECT id FROM orders WHERE paid_at > CURRENT_DATE - INTERVAL '7 days'
			SAME      | SELECT id FROM orders WHERE CURRENT_DATE - on_day <= 7                       | SELECT id FROM orders WHERE on_day >= CURRENT_DATE - 7
			DIFFERENT | SELECT id FROM orders WHERE amount > 5                                       | SELECT id FROM orders WHERE amount >= 5
			SAME      | SELECT id FROM orders WHERE small < 40000                                    | SELECT id FROM orders WHERE small <= 39999
			DIFFERENT | SELECT id FROM orders WHERE price > 900.5                                    | SELECT id FROM orders WHERE price >= 900.5
			DIFFERENT | SELECT id FROM orders WHERE lower(code) = 'ab12'                             | SELECT id FROM orders WHERE code = 'ab12'
			DIFFERENT | SELECT id FROM orders WHERE code ILIKE 'ab%'                                 | SELECT id FROM orders WHERE code LIKE 'ab%'
			SAME      | SELECT id FROM orders WHERE left(code, 2) = 'AB'                             | SELECT id FROM orders WHERE code LIKE 'AB%'
			DIFFERENT | SELECT id FROM users WHERE name = 'kim'                                      | SELECT id FROM users WHERE name LIKE 'kim%'
			SAME      | SELECT id FROM orders WHERE state::text = 'done'                             | SELECT id FROM orders WHERE state = 'done'
			DIFFERENT | SELECT id FROM orders WHERE flag IS NOT FALSE AND state = 'open'             | SELECT id FROM orders WHERE state = 'open'
			DIFFERENT | SELECT id FROM users WHERE id NOT IN (SELECT user_id FROM orders)            | SELECT u.id FROM users u WHERE NOT EXISTS (SELECT 1 FROM orders o WHERE o.user_id = u.id)
			SAME      | SELECT id FROM users WHERE id IN (SELECT user_id FROM orders)                | SELECT u.id FROM users u WHERE EXISTS (SELECT 1 FROM orders o WHERE o.user_id = u.id)
			DIFFERENT | SELECT MAX(amount) FROM orders                                               | SELECT MAX(amount) FROM (SELECT amount FROM orders FETCH FIRST 10000 ROWS ONLY) t
			UNKNOWN   | SELECT DISTINCT ON (user_id) id FROM orders ORDER BY user_id, paid_at        | SELECT DISTINCT ON (user_id) id FROM orders ORDER BY user_id, amount
			SAME      | SELECT id FROM orders WHERE CAST(paid_at AS text) LIKE '2026-06-01%'               | SELECT id FROM orders WHERE paid_at >= '2026-06-01' AND paid_at < '2026-06-02'
			SAME      | SELECT id FROM orders WHERE code <> '2026-06-01-001'                             | SELECT id FROM orders WHERE code != '2026-06-01-001'
			UNKNOWN   | SELECT id FROM orders WHERE code::int = 3                                    | SELECT id FROM orders WHERE code = '3'
			""")
	void edgesAreCompared(Result expected, String original, String rewritten) throws Exception {
		try (Connection connection = open(); Statement statement = connection.createStatement()) {
			statement.execute("SET search_path = edge");
			assertThat(RewriteCheck.compare(connection, "edge", List.of("users", "orders"), Engine.POSTGRES.read(original), Engine.POSTGRES.read(rewritten), 30))
				.isEqualTo(expected);
		}
	}

	private static Connection open() throws Exception {
		return DriverManager.getConnection("jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/postgres", "postgres", "root");
	}

}
