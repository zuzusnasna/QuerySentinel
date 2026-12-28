package com.querysentinel.advisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.querysentinel.common.Engine;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.SelectParser;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import net.sf.jsqlparser.statement.select.Select;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.lifecycle.Startables;

/**
 * 재작성 규칙이 고른 행을 바꾸지 않는지 실제 MySQL과 PostgreSQL에서 확인한다.
 * 조건은 rewrite-rules-*.txt에 한 줄씩 있다. {@code +}는 바꿔야 하는 조건, {@code -}는 바꾸면 안 되는 조건이다.
 */
class RewriteRuleEquivalenceTests {

	private static final GenericContainer<?> MYSQL = new GenericContainer<>("mysql:8.4").withExposedPorts(3306).withEnv("MYSQL_ROOT_PASSWORD", "root")
		.withEnv("MYSQL_DATABASE", "rules").waitingFor(Wait.forLogMessage(".*ready for connections.*port: 3306 .*", 1));

	private static final GenericContainer<?> POSTGRES = new GenericContainer<>("postgres:16-alpine").withExposedPorts(5432).withEnv("POSTGRES_PASSWORD", "root")
		.waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*", 2));

	private static final Map<Engine, Connection> CONNECTIONS = new TreeMap<>();

	private static final Map<String, String> COLUMNS = Map.ofEntries(Map.entry("id", "int"), Map.entry("i", "int"), Map.entry("j", "int"), Map.entry("n", "bigint"),
			Map.entry("d", "decimal"), Map.entry("s", "varchar"), Map.entry("b", "varchar"), Map.entry("c", "char"), Map.entry("t", "timestamp"), Map.entry("tz", "timestamp"), Map.entry("dt", "date"),
			Map.entry("bin", "varbinary"), Map.entry("u", "uuid"), Map.entry("key16", "binary"), Map.entry("ip", "int"), Map.entry("e", "bigint"), Map.entry("ms", "bigint"), Map.entry("f", "double"));

	@BeforeAll
	static void start() throws Exception {
		Startables.deepStart(MYSQL, POSTGRES).join();
		Connection mysql = DriverManager.getConnection("jdbc:mysql://" + MYSQL.getHost() + ":" + MYSQL.getMappedPort(3306) + "/rules?allowPublicKeyRetrieval=true&useSSL=false", "root", "root");
		Connection postgres = DriverManager.getConnection("jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/postgres", "postgres", "root");
		CONNECTIONS.put(Engine.MYSQL, mysql);
		CONNECTIONS.put(Engine.POSTGRES, postgres);
		String columns = "id int PRIMARY KEY, i int, j int, n bigint, d decimal(12,2), s varchar(40)%s, b varchar(40)%s, c char(6), t %s, dt date, bin %s, u %s, ip bigint, e bigint, ms bigint, f double precision, %s";
		execute(mysql, "CREATE TABLE r (" + columns.formatted("", " COLLATE utf8mb4_bin", "datetime(3)", "varbinary(16)", "char(36)", "key16 binary(16)") + ")");
		execute(postgres, "CREATE TABLE r (" + columns.formatted("", "", "timestamp(3)", "bytea", "uuid", "tz timestamptz") + ")");
		for (Connection connection : CONNECTIONS.values()) {
			fill(connection, connection == postgres);
		}
		padded(mysql);
	}

	@AfterAll
	static void stop() throws Exception {
		for (Connection connection : CONNECTIONS.values()) {
			connection.close();
		}
	}

	/** 경계 근처의 값을 컬럼마다 다른 간격으로 섞어, 두 컬럼을 함께 쓰는 조건도 여러 짝을 보게 한다. */
	private static void fill(Connection connection, boolean postgres) throws Exception {
		List<String> texts = List.of("AB", "ab", "Ab", "AB ", " AB", "ABC", "abc", "ABCD", "AB-1", "AB-12", "A", "", " ", "B", "XAB", "A%", "A%B", "A_", "A_1", "AX1", "A\\B", "1", "01", "1.0", "12", "12:30", "123",
				"-1", "0", "10.0.0.1", "10.0.0.12", "가나", "가나다", "é", "e", "AB1", "AB9x", "kim@a.com", "Kim@a.com", "kim", "kim@", "ORD-1", "1-X", "ORD-", "7-AB", "77-AB", "AB\t", "ABB", "AC", "ß", "ss", "a,b", "NULL");
		List<Long> numbers = new ArrayList<>(List.of(-1000L, -101L, -100L, -99L, -11L, -10L, -9L, -6L, -5L, -4L, 95L, 96L, 99L, 100L, 101L, 104L, 105L, 106L, 299L, 300L, 301L, 999L, 1000L, 1001L, 1234L, 1234567L));
		for (long small = -3; small <= 45; small++) {
			numbers.add(small);
		}
		List<String> times = new ArrayList<>();
		for (String day : List.of("2024-02-28", "2024-02-29", "2024-12-31", "2025-01-01", "2025-12-28", "2025-12-29", "2025-12-31", "2026-01-01", "2026-01-31", "2026-02-01", "2026-02-28", "2026-03-01", "2026-03-14",
				"2026-03-15", "2026-03-16", "2026-03-31", "2026-04-01", "2026-06-30", "2026-07-01", "2026-09-30", "2026-10-01", "2026-12-31", "2027-01-01", "2027-01-03", "1999-12-31", "1970-01-01", "2036-12-31")) {
			for (String time : List.of("00:00:00.000", "00:00:00.001", "00:00:01.000", "08:59:59.999", "09:00:00.000", "09:29:59.000", "09:30:00.000", "09:30:59.999", "10:00:00.000", "14:59:59.000", "15:00:00.000", "23:59:59.000", "23:59:59.999")) {
				times.add("'" + day + " " + time + "'");
			}
		}
		String now = postgres ? "CURRENT_DATE" : "CURDATE()";
		for (int days : new int[] { -800, -400, -366, -365, -364, -70, -62, -61, -60, -59, -35, -32, -31, -30, -29, -28, -15, -14, -13, -9, -8, -7, -6, -5, -4, -3, -2, -1, 0, 1, 2, 3, 4, 5, 6, 7, 8, 14, 30, 31, 365, 366 }) {
			for (int seconds : new int[] { 0, 1, 43200, 86399 }) {
				times.add(postgres ? "CURRENT_DATE + INTERVAL '%d days' + INTERVAL '%d seconds'".formatted(days, seconds) : "CURDATE() + INTERVAL %d DAY + INTERVAL %d SECOND".formatted(days, seconds));
			}
		}
		List<String> rows = new ArrayList<>();
		for (int id = 0; id < 6000; id++) {
			String time = id % 97 == 0 ? "NULL" : times.get(id % times.size());
			String epoch = time.equals("NULL") ? "NULL" : postgres ? "EXTRACT(EPOCH FROM CAST(CAST(" + time + " AS timestamp) AS timestamptz))" : "UNIX_TIMESTAMP(CAST(" + time + " AS DATETIME(3)))";
			long number = numbers.get(id % numbers.size());
			long other = numbers.get((id / numbers.size()) % numbers.size());
			String text = quoted(texts.get(id % texts.size()), postgres);
			rows.add("(%d, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s)".formatted(id, id % 89 == 0 ? "NULL" : number, id % 83 == 0 ? "NULL" : other, id % 79 == 0 ? "NULL" : number * 3,
					id % 73 == 0 ? "NULL" : number + "." + List.of("00", "01", "50", "99").get(id % 4), id % 71 == 0 ? "NULL" : text, id % 67 == 0 ? "NULL" : text,
					id % 61 == 0 ? "NULL" : quoted(texts.get(id % texts.size()).substring(0, Math.min(5, texts.get(id % texts.size()).length())), postgres), time,
					time.equals("NULL") ? "NULL" : "CAST(" + time + " AS date)", postgres ? "decode('%s', 'hex')".formatted(id % 2 == 0 ? "a1b2" : "a1") : id % 2 == 0 ? "UNHEX('A1B2')" : "UNHEX('A1')",
					"'" + uuid(id) + "'", id % 59 == 0 ? "NULL" : 167772160L + id % 20, epoch.equals("NULL") ? "NULL" : "FLOOR(" + epoch + ")", epoch.equals("NULL") ? "NULL" : "FLOOR(" + epoch + " * 1000)", number / 4.0, postgres ? time : "UUID_TO_BIN('" + uuid(id) + "')"));
		}
		execute(connection, "INSERT INTO r VALUES " + String.join(",", rows));
		execute(connection, "UPDATE r SET n = NULL WHERE id = 5");
		execute(connection, "INSERT INTO r (id, dt) VALUES (9005, '9999-12-31')");
		execute(connection, "INSERT INTO r (id, e, ms) VALUES (9001, -1, -1), (9002, 0, 0), (9003, 32536771199, 32536771199999), (9004, 32536771200, 32536771200000)");
	}

	private static void padded(Connection mysql) throws Exception {
		execute(mysql, "CREATE TABLE padded LIKE r");
		execute(mysql, "ALTER TABLE padded MODIFY s varchar(40) COLLATE utf8mb4_general_ci, MODIFY c char(6) COLLATE utf8mb4_general_ci");
		execute(mysql, "INSERT INTO padded SELECT * FROM r");
	}

	private static String uuid(int id) {
		return "0b7e3c1a-0000-4000-8000-0000000000%02d".formatted(id % 50);
	}

	private static String quoted(String text, boolean postgres) {
		return "'" + (postgres ? text : text.replace("\\", "\\\\")) + "'";
	}

	static Stream<String> mysql() throws Exception {
		return lines("rewrite-rules-mysql.txt");
	}

	static Stream<String> postgres() throws Exception {
		return lines("rewrite-rules-postgres.txt");
	}

	private static Stream<String> lines(String name) throws Exception {
		try (var input = RewriteRuleEquivalenceTests.class.getResourceAsStream("/" + name)) {
			return new String(input.readAllBytes(), StandardCharsets.UTF_8).lines().filter(line -> line.startsWith("+") || line.startsWith("-")).toList().stream();
		}
	}

	@ParameterizedTest
	@MethodSource("mysql")
	void keepsRowsOnMySql(String line) throws Exception {
		check(Engine.MYSQL, line);
	}

	@ParameterizedTest
	@MethodSource("postgres")
	void keepsRowsOnPostgres(String line) throws Exception {
		check(Engine.POSTGRES, line);
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			BOTH     | SELECT i, COUNT(*) c FROM r GROUP BY i HAVING i > 5 ORDER BY i                            | WHERE i > 5 GROUP BY i ORDER BY i
			BOTH     | SELECT i, COUNT(*) c FROM r WHERE j = 3 OR j = 4 GROUP BY i HAVING i > 5 AND COUNT(*) > 1 ORDER BY i | WHERE (j = 3 OR j = 4) AND i > 5 GROUP BY i HAVING COUNT(*) > 1
			BOTH     | SELECT i, COUNT(*) c FROM r GROUP BY i HAVING i = 5 OR i IS NULL ORDER BY i               | WHERE (i = 5 OR i IS NULL)
			BOTH     | SELECT DISTINCT id, i FROM r WHERE i > 5 ORDER BY id                                      | SELECT id, i FROM r
			BOTH     | SELECT COUNT(DISTINCT id) FROM r WHERE i > 5                                              | COUNT(id)
			BOTH     | SELECT COUNT(DISTINCT id) FROM r GROUP BY i HAVING MAX(j) > 5 ORDER BY i                  | COUNT(id)
			BOTH     | SELECT id FROM r ORDER BY id + 0 LIMIT 5                                                  | ORDER BY id LIMIT 5
			BOTH     | SELECT COUNT(*) FROM (SELECT id FROM r WHERE i > 5 ORDER BY t) x                          | WHERE i > 5) x
			BOTH     | SELECT id, t FROM r WHERE i = 5 UNION ALL SELECT id, t FROM r WHERE i = 6 ORDER BY id DESC LIMIT 7 | ORDER BY id DESC LIMIT 7) UNION ALL (
			BOTH     | SELECT id FROM r WHERE i = 5 UNION ALL SELECT id FROM r WHERE i = 6 ORDER BY id LIMIT 7 OFFSET 3 | LIMIT 10) UNION ALL (
			MYSQL    | SELECT a.id FROM r a LEFT JOIN r b ON b.id = a.j WHERE a.i = 5 ORDER BY a.id              | FROM r a WHERE a.i = 5
			BOTH     | SELECT a.id, a.s FROM r a JOIN r b ON b.id = a.j WHERE a.i = 5 OR b.i = 6 ORDER BY a.id        | UNION
			POSTGRES | SELECT x.id FROM (SELECT id, i FROM r OFFSET 0) x WHERE x.i = 5 ORDER BY x.id             | FROM r) x
			POSTGRES | WITH x AS MATERIALIZED (SELECT id, i FROM r) SELECT x.id FROM x WHERE x.i = 5 ORDER BY x.id | WITH x AS (SELECT
			BOTH     | SELECT x.g, x.n FROM (SELECT DATE(t) AS g, COUNT(*) AS n FROM r GROUP BY DATE(t)) x WHERE x.g = '2026-03-15' | WHERE DATE(t) = '2026-03-15' GROUP BY
			POSTGRES | SELECT DATE(t) AS g, COUNT(*) AS n FROM r GROUP BY DATE(t) HAVING DATE(t) >= '2026-03-15' ORDER BY g | WHERE DATE(t) >= '2026-03-15' GROUP BY
			""")
	void keepsResultWhenSimplified(String engines, String sql, String expected) throws Exception {
		for (Engine engine : engines.equals("BOTH") ? List.of(Engine.MYSQL, Engine.POSTGRES) : List.of(Engine.valueOf(engines))) {
			String rewritten = simplified(engine, sql);
			assertThat(rewritten).contains(expected);
			assertThat(rows(engine, rewritten)).as(rewritten).isEqualTo(rows(engine, sql)).isNotEmpty();
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "SELECT i, COUNT(*) FROM r GROUP BY i HAVING COUNT(*) > 5", "SELECT i, COUNT(*) FROM r GROUP BY i HAVING MAX(i) > 5", "SELECT j AS i, COUNT(*) FROM r GROUP BY i HAVING i > 5",
			"SELECT DISTINCT i FROM r", "SELECT COUNT(DISTINCT i) FROM r", "SELECT id FROM r ORDER BY f + 1", "SELECT id FROM r ORDER BY 1 - id",
			"SELECT a.id FROM r a LEFT JOIN r b ON b.id = a.j WHERE b.i = 5", "SELECT a.id FROM r a LEFT JOIN r b ON b.i = a.j", "SELECT a.id FROM r a JOIN r b ON b.id = a.j",
			"SELECT a.* FROM r a LEFT JOIN r b ON b.id = a.j", "SELECT a.id FROM r a LEFT JOIN r b ON b.id = a.j LEFT JOIN r c ON c.id = b.j WHERE c.i = 1",
			"SELECT id FROM r WHERE i = 5 UNION SELECT id FROM r ORDER BY id LIMIT 3", "SELECT id, i AS x FROM r UNION ALL SELECT id, j FROM r ORDER BY x LIMIT 3",
			"SELECT COUNT(*) FROM (SELECT id FROM r ORDER BY t LIMIT 5) x",
			"SELECT DISTINCT a.i FROM r a JOIN r b ON b.i = a.j", "SELECT DISTINCT a.id, b.i FROM r a JOIN r b ON b.i = a.j", "SELECT DISTINCT a.id FROM r a LEFT JOIN r b ON b.i = a.j",
			"SELECT DISTINCT a.id, a.i FROM r a JOIN r b ON b.i = a.j ORDER BY a.i LIMIT 3",
			"SELECT x.id FROM (SELECT id, ROW_NUMBER() OVER (PARTITION BY i ORDER BY j DESC) AS rn FROM r) x WHERE x.rn = 1",
			"SELECT x.id FROM (SELECT id, ROW_NUMBER() OVER (PARTITION BY i ORDER BY id DESC) AS rn FROM r) x WHERE x.rn <= 2",
			"SELECT x.id, x.rn FROM (SELECT id, ROW_NUMBER() OVER (PARTITION BY i ORDER BY id DESC) AS rn FROM r) x WHERE x.rn = 1",
			"SELECT x.id FROM (SELECT id, ROW_NUMBER() OVER (ORDER BY t DESC) AS rn FROM r) x WHERE x.rn <= 10",
			"SELECT x.id FROM (SELECT id, ROW_NUMBER() OVER (ORDER BY id) AS rn FROM r) x WHERE x.rn > 10",
			"SELECT x.id, x.rn FROM (SELECT id, ROW_NUMBER() OVER (ORDER BY id) AS rn FROM r) x WHERE x.rn <= 10",
			// 같은 이름의 CTE에는 r의 기본 키가 없다
			"WITH r AS (SELECT j AS id FROM other) SELECT DISTINCT id FROM r",
			"WITH r AS (SELECT j AS id, i FROM other) SELECT x.id FROM (SELECT id, i, ROW_NUMBER() OVER (ORDER BY id) AS rn FROM r) x WHERE x.rn <= 10",
			"SELECT x.id FROM (SELECT id, ROW_NUMBER() OVER (ORDER BY id) AS rn FROM r WHERE SYSDATE() > t) x WHERE x.rn <= 10",
			"SELECT x.id FROM (SELECT id, RANK() OVER (PARTITION BY i ORDER BY id DESC) AS rn FROM r) x WHERE x.rn = 1",
			"SELECT a.id, b.total FROM r a JOIN (SELECT i, SUM(j) AS total FROM r GROUP BY i) b ON b.i = a.id",
			"SELECT a.id, b.total FROM r a JOIN (SELECT i, SUM(j) AS total FROM r GROUP BY i) b ON b.i = a.j WHERE a.i > 5",
			"SELECT a.id, b.total FROM r a LEFT JOIN (SELECT i, SUM(j) AS total FROM r GROUP BY i) b ON b.i = a.id WHERE a.i > 5",
			"SELECT a.id, b.total FROM r a JOIN (SELECT i, SUM(j) AS total FROM r GROUP BY i HAVING SUM(j) > 1) b ON b.i = a.id WHERE a.i > 5",
			"SELECT a.id, b.total FROM r a JOIN (SELECT i, SUM(j) AS total FROM r GROUP BY i) b ON b.i = a.id WHERE a.i > 5 AND b.total > 1",
			"SELECT a.s FROM r a JOIN r b ON b.id = a.j WHERE a.i = 5 OR b.i = 6", "SELECT a.id FROM r a JOIN r b ON b.i = a.j WHERE a.i = 5 OR b.i = 6",
			"SELECT a.id FROM r a JOIN r b ON b.id = a.j WHERE a.i = 5 OR b.j = 6", "SELECT a.id FROM r a JOIN r b ON b.id = a.j WHERE a.i = 5 OR b.i = 6 ORDER BY a.s",
			"SELECT id FROM r ORDER BY t, DATE(t), id",
			"SELECT x.id FROM (SELECT id, j, ROW_NUMBER() OVER (PARTITION BY i ORDER BY id) AS rn FROM r) x WHERE x.rn = 2 AND x.j = 3",
			"SELECT x.id FROM (SELECT id, i, ROW_NUMBER() OVER (ORDER BY id) AS rn FROM r) x WHERE x.rn = 2 AND x.i = 3",
			"SELECT x.id FROM (SELECT id, s, ROW_NUMBER() OVER (PARTITION BY s ORDER BY j, id) AS rn FROM r) x WHERE x.rn = 1 AND x.s COLLATE utf8mb4_bin = 'ab'",
			"SELECT x.id FROM (SELECT ROW_NUMBER() OVER (PARTITION BY i ORDER BY id) AS rn FROM r) x WHERE x.rn = 1", "SELECT id FROM r ORDER BY DATE(t), id, t", "SELECT id FROM r ORDER BY DATE(t) DESC, t, id" })
	void leavesOtherStructuresAlone(String sql) {
		Select select = SelectParser.parse(sql).select();
		assertThat(OrRule.unionAcrossJoin(select, Map.of("r", table(Engine.MYSQL)))).isEmpty();
		assertThat(StructureRule.simplify(select, Map.of("r", table(Engine.MYSQL)))).isEmpty();
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			BOTH  | SELECT x.i, x.id FROM (SELECT i, id, ROW_NUMBER() OVER (PARTITION BY i ORDER BY j DESC, id DESC) AS rn FROM r) x WHERE x.rn = 1 AND x.i IN (5, 6) | FROM r WHERE i IN (5, 6)) x
			BOTH  | SELECT x.id FROM (SELECT id, i AS grp, ROW_NUMBER() OVER (PARTITION BY i ORDER BY j, id) AS rn FROM r WHERE j > 2) x WHERE x.grp = 5 AND x.rn <= 3     | AND i = 5) x
			BOTH  | SELECT DISTINCT a.id, a.s FROM r a JOIN r b ON b.i = a.j WHERE a.i > 5 AND b.d > 10                                   | EXISTS (SELECT 1 FROM r
			BOTH  | SELECT DISTINCT a.* FROM r a INNER JOIN r b ON b.id = a.j AND b.i > 3 WHERE a.i < 40                                  | EXISTS (SELECT 1 FROM r
			BOTH  | SELECT DISTINCT a.id FROM r a JOIN r b ON b.i = a.j WHERE a.i > 5 ORDER BY a.id LIMIT 9                              | EXISTS (SELECT 1 FROM r
			BOTH  | SELECT x.id, x.i FROM (SELECT id, i, ROW_NUMBER() OVER (PARTITION BY i ORDER BY id DESC) AS rn FROM r) x WHERE x.rn = 1 | MAX(id)
			BOTH  | SELECT x.id FROM (SELECT t.id, t.i, ROW_NUMBER() OVER (PARTITION BY t.i ORDER BY t.id) AS rn FROM r t WHERE t.j > 5) x WHERE x.rn = 1 | MIN(t.id)
			BOTH  | SELECT a.id, a.i, b.total, b.c FROM r a JOIN (SELECT i, SUM(j) AS total, COUNT(*) AS c FROM r GROUP BY i) b ON b.i = a.id WHERE a.i > 5 ORDER BY a.id | GROUP BY a.id
			BOTH  | WITH b AS (SELECT i, MAX(j) AS top FROM r WHERE d > 10 GROUP BY i) SELECT a.id, b.top FROM r a JOIN b ON b.i = a.id WHERE a.i > 5 | GROUP BY a.id
			BOTH  | SELECT a.id, b.id FROM r a JOIN r b ON b.id = a.j WHERE a.i = 5 OR b.i = 6                                            | UNION SELECT
			BOTH  | SELECT a.id, a.s FROM r a JOIN r b ON a.j = b.id WHERE (a.i = 5 OR b.i = 6) AND a.d > 0                               | UNION SELECT
			BOTH  | SELECT DISTINCT a.id FROM r a JOIN r b ON b.i = a.i                                                                 | EXISTS (SELECT 1 FROM r
			BOTH  | SELECT x.id, x.i FROM (SELECT id, i, ROW_NUMBER() OVER (ORDER BY t DESC, id DESC) AS rn FROM r) x WHERE x.rn <= 10 | ORDER BY t DESC, id DESC LIMIT 10
			BOTH  | SELECT x.id FROM (SELECT a.id, ROW_NUMBER() OVER (ORDER BY a.id) AS rn FROM r a WHERE a.i > 5) x WHERE x.rn < 6       | ORDER BY a.id LIMIT 5
			MYSQL | SELECT id, i FROM r HAVING i = 5                                                                               | WHERE i = 5
			MYSQL | SELECT id, t FROM r ORDER BY DATE(t), t, id LIMIT 20                                                                  | ORDER BY t, id LIMIT 20
			MYSQL | SELECT id, t FROM r ORDER BY YEAR(t) DESC, t DESC, id LIMIT 20                                                        | ORDER BY t DESC, id LIMIT 20
			""")
	void keepsRowsWhenRestructured(String engines, String sql, String expected) throws Exception {
		for (Engine engine : engines.equals("BOTH") ? List.of(Engine.MYSQL, Engine.POSTGRES) : List.of(Engine.valueOf(engines))) {
			String rewritten = simplified(engine, sql);
			assertThat(rewritten.replace("`", "")).contains(expected);
			assertThat(rows(engine, rewritten)).as(rewritten).isNotEmpty().containsExactlyInAnyOrderElementsOf(rows(engine, sql));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"SELECT a.id, COALESCE(x.c, 0) FROM r a LEFT JOIN (SELECT i, COUNT(*) AS c FROM r GROUP BY i) x ON x.i = a.j WHERE a.i > 5",
			"SELECT a.id, x.total, x.top AS best FROM r a LEFT JOIN (SELECT i, SUM(j) AS total, MAX(d) AS top FROM r WHERE d > 10 GROUP BY i) x ON a.j = x.i WHERE a.i > 5",
			"SELECT a.id, COALESCE(x.total, -1) AS t FROM r a LEFT JOIN (SELECT i, SUM(j) AS total FROM r GROUP BY i) x ON x.i = a.id WHERE a.i > 5 ORDER BY t, a.id" })
	void keepsRowsWhenAggregateIsCorrelated(String sql) throws Exception {
		for (Engine engine : List.of(Engine.MYSQL, Engine.POSTGRES)) {
			String rewritten = engine.write(SubqueryRule.correlated(SelectParser.parse(engine.read(sql)).select(), Map.of("r", table(engine))).orElseThrow());
			assertThat(rows(engine, rewritten)).as(rewritten).isNotEmpty().containsExactlyInAnyOrderElementsOf(rows(engine, sql));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"SELECT a.id, x.c FROM r a LEFT JOIN (SELECT i, COUNT(*) AS c FROM r GROUP BY i) x ON x.i = a.j",
			"SELECT a.id, COALESCE(x.c, 1) FROM r a LEFT JOIN (SELECT i, COUNT(*) AS c FROM r GROUP BY i) x ON x.i = a.j",
			"SELECT a.id, x.total FROM r a JOIN (SELECT i, SUM(j) AS total FROM r GROUP BY i) x ON x.i = a.j",
			"SELECT a.id, x.total FROM r a LEFT JOIN (SELECT i, SUM(j) AS total FROM r GROUP BY i) x ON x.i = a.j WHERE x.total > 1",
			"SELECT a.id, x.total FROM r a LEFT JOIN (SELECT i, SUM(j) AS total FROM r GROUP BY i) x ON x.i = a.j ORDER BY x.total",
			"SELECT a.id, x.total FROM r a LEFT JOIN (SELECT i, SUM(j) AS total FROM r GROUP BY i HAVING SUM(j) > 1) x ON x.i = a.j",
			"SELECT a.id, x.total FROM r a LEFT JOIN (SELECT i, SUM(j) AS total FROM r GROUP BY i, j) x ON x.i = a.j",
			"SELECT a.id, x.i FROM r a LEFT JOIN (SELECT i, SUM(j) AS total FROM r GROUP BY i) x ON x.i = a.j",
			"SELECT a.id, x.total FROM r a LEFT JOIN (SELECT s, SUM(j) AS total FROM r GROUP BY s) x ON x.s = a.s" })
	void leavesJoinedAggregatesThatCannotBeCorrelated(String sql) {
		assertThat(SubqueryRule.correlated(SelectParser.parse(sql).select(), Map.of("r", table(Engine.MYSQL)))).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "SELECT id FROM r ORDER BY DATE(tz), tz, id" })
	void keepsCoarseSortOnPostgres(String sql) {
		assertThat(StructureRule.simplify(SelectParser.parse(sql).select(), Map.of("r", table(Engine.POSTGRES)))).isEmpty();
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SELECT f.id, f.i FROM r f WHERE f.i IN (1, 2, 5) AND f.t = (SELECT MAX(g.t) FROM r g WHERE g.i = f.i) ORDER BY f.id
			SELECT f.id AS x, f.i FROM r f WHERE f.i > 0 AND f.j = (SELECT MIN(g.j) FROM r g WHERE f.i = g.i) ORDER BY x
			""")
	void keepsRowsWhenLatestPerGroupIsRanked(String sql) throws Exception {
		for (Engine engine : List.of(Engine.MYSQL, Engine.POSTGRES)) {
			String rewritten = engine.write(SubqueryRule.rankedInsteadOfMax(SelectParser.parse(engine.read(sql)).select(), Map.of("r", table(engine))).orElseThrow());
			assertThat(rows(engine, rewritten)).as(rewritten).isEqualTo(rows(engine, sql)).isNotEmpty();
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {
			// 다른 컬럼의 조건은 최댓값을 구하는 범위가 달라진다
			"SELECT f.id FROM r f WHERE f.i = 1 AND f.j > 0 AND f.t = (SELECT MAX(g.t) FROM r g WHERE g.i = f.i)",
			"SELECT f.id FROM r f WHERE f.i = 1 AND f.t = (SELECT MAX(g.t) FROM r g WHERE g.i = f.i AND g.j > 0)",
			"SELECT f.id FROM r f WHERE f.t = (SELECT MAX(g.t) FROM r g WHERE g.i = f.i)",
			"SELECT f.id FROM r f WHERE f.i = 1 AND f.t = (SELECT MAX(g.t) FROM r g WHERE g.i = f.j)",
			"SELECT f.id FROM r f WHERE f.i = 1 AND f.s = (SELECT MAX(g.s) FROM r g WHERE g.i = f.i)",
			"SELECT f.id FROM r f WHERE f.i = 1 AND f.t = (SELECT MAX(g.t) FROM r g WHERE g.i = f.i) LIMIT 1" })
	void keepsMaxSubqueryThatCannotBeRanked(String sql) {
		assertThat(SubqueryRule.rankedInsteadOfMax(SelectParser.parse(sql).select(), Map.of("r", table(Engine.MYSQL)))).isEmpty();
	}

	/** 날짜를 쓴 글자는 DateStyle을 따른다. ISO가 아니면 날짜로 바꾼 조건은 다른 행을 고르므로 PostgreSQL에서는 풀지 않는다. */
	@ParameterizedTest
	@ValueSource(strings = { "dt::text = '2026-03-15'", "CAST(t AS text) LIKE '2026-03-15%'" })
	void leavesDateTextThatDependsOnDateStyle(String condition) throws Exception {
		String sql = "SELECT id FROM r WHERE " + condition;
		Connection postgres = CONNECTIONS.get(Engine.POSTGRES);
		List<Integer> iso = ids(Engine.POSTGRES, sql);
		// JDBC 드라이버는 연결의 DateStyle을 ISO가 아니게 두면 끊으므로, 함수 안에서만 바꾼다
		execute(postgres, "CREATE OR REPLACE FUNCTION dmy_ids(q text) RETURNS SETOF int LANGUAGE plpgsql SET datestyle = 'SQL, DMY' AS 'BEGIN RETURN QUERY EXECUTE q; END'");
		assertThat(ids(Engine.POSTGRES, "SELECT id FROM dmy_ids('" + sql.replace("'", "''") + "') AS f(id)")).isNotEqualTo(iso);
		assertThat(RewriteRule.unwrap(SelectParser.parse(Engine.POSTGRES.read(sql)).select(), Map.of("r", table(Engine.POSTGRES)))).isEmpty();
	}

	/** 원래 조건을 남기고 덧붙인 날짜 조건은 DateStyle이 ISO가 아니어도 같은 행을 고른다. */
	@ParameterizedTest
	@ValueSource(strings = { "CONCAT(dt, '') = '2026-03-15'", "CONCAT(dt, '') IN ('2026-03-14', '2026-03-15')", "CONCAT(DATE(t), '') = '2026-03-15'",
			"CONCAT(DATE(tz), '') = '2026-03-15'" })
	void keepsRowsUnderOtherDateStyleWithImpliedDate(String condition) throws Exception {
		String sql = "SELECT id FROM r WHERE " + condition;
		Select select = SelectParser.parse(Engine.POSTGRES.read(sql)).select();
		assertThat(RewriteRule.unwrap(select, Map.of("r", table(Engine.POSTGRES)))).isNotEmpty();
		String rewritten = Engine.POSTGRES.write(select.toString());
		List<Integer> iso = ids(Engine.POSTGRES, sql);
		assertThat(iso).isNotEmpty();
		assertThat(ids(Engine.POSTGRES, rewritten)).as(rewritten).isEqualTo(iso);
		for (String style : List.of("SQL, DMY", "SQL, MDY", "German", "Postgres, MDY")) {
			execute(CONNECTIONS.get(Engine.POSTGRES), "CREATE OR REPLACE FUNCTION styled_ids(q text) RETURNS SETOF int LANGUAGE plpgsql SET datestyle = '" + style
					+ "' AS 'BEGIN RETURN QUERY EXECUTE q; END'");
			List<Integer> original = styled(sql);
			assertThat(original).as(style + "에서는 글자 모양이 달라야 한다").isNotEqualTo(iso);
			assertThat(styled(rewritten)).as(style + ": " + rewritten).isEqualTo(original);
		}
	}

	private static List<Integer> styled(String sql) throws Exception {
		return ids(Engine.POSTGRES, "SELECT id FROM styled_ids('" + sql.replace("'", "''") + "') AS f(id)");
	}

	/** SIMPLIFY_QUERY는 구조를 바꾼 뒤 조건까지 푼 쿼리를 낸다. */
	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			BOTH     | SELECT x.id FROM (SELECT id, t FROM r) x WHERE DATE(x.t) = '2026-03-15' ORDER BY x.id                             | t >= '2026-03-15
			POSTGRES | SELECT DATE(t) AS g, COUNT(*) AS n FROM r GROUP BY DATE(t) HAVING DATE(t) >= '2026-03-15' ORDER BY g              | t >= '2026-03-15
			MYSQL    | SELECT COUNT(*) FROM r a LEFT JOIN r b ON b.id = a.j WHERE a.i + 0 = 5                                            | i = 5
			""")
	void keepsResultWhenSimplifiedAndUnwrapped(String engines, String sql, String expected) throws Exception {
		for (Engine engine : engines.equals("BOTH") ? List.of(Engine.MYSQL, Engine.POSTGRES) : List.of(Engine.valueOf(engines))) {
			Draft draft = StructureRule.simplify(new AdvisorInput(engine.read(sql), Map.of("r", table(engine)), null, mock(Measurement.class), null)).orElseThrow();
			String rewritten = engine.write(draft.rewrittenSql());
			assertThat(rewritten.replace("`", "")).contains(expected);
			assertThat(rows(engine, rewritten)).as(rewritten).isEqualTo(rows(engine, sql)).isNotEmpty();
		}
	}

	/** 조건부 집계의 조건을 WHERE로 옮겨도, 맞는 행이 없거나 모두 맞거나 맞는 행이 모두 NULL일 때까지 값이 같다. */
	@ParameterizedTest
	@ValueSource(strings = {
			"SELECT SUM(CASE WHEN i = 5 THEN j ELSE 0 END) FROM r",
			"SELECT SUM(CASE WHEN i = -99999 THEN j ELSE 0 END) FROM r",
			"SELECT SUM(CASE WHEN id > -1 THEN j ELSE 0 END) FROM r",
			"SELECT SUM(CASE WHEN j IS NULL THEN j ELSE 0 END) FROM r",
			"SELECT SUM(CASE WHEN id = 9005 THEN j ELSE 0 END) FROM r WHERE id = 9005",
			"SELECT SUM(CASE WHEN i = 5 THEN j ELSE 0 END) FROM r WHERE id < 0",
			"SELECT SUM(CASE WHEN i = 5 THEN 1 ELSE 0 END) AS hit, SUM(CASE WHEN i = 5 THEN d ELSE 0 END) AS total FROM r WHERE j > 2 OR j < 0",
			"SELECT COUNT(CASE WHEN s = 'AB' THEN 1 END), SUM(CASE WHEN s = 'AB' THEN d END), MAX(CASE WHEN s = 'AB' THEN t END) FROM r",
			"SELECT COUNT(CASE WHEN i = -99999 THEN 1 END), SUM(CASE WHEN i = -99999 THEN d END) FROM r" })
	void keepsAggregatesWhenConditionMovesToWhere(String sql) throws Exception {
		for (Engine engine : List.of(Engine.MYSQL, Engine.POSTGRES)) {
			Select select = SelectParser.parse(engine.read(sql)).select();
			assertThat(StructureRule.simplify(select, Map.of("r", table(engine)))).isNotEmpty();
			String rewritten = engine.write(select.toString());
			assertThat(rows(engine, rewritten)).as(rewritten).isEqualTo(rows(engine, sql));
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"SELECT SUM(CASE WHEN i = 5 THEN j ELSE 1 END) FROM r",
			"SELECT COUNT(CASE WHEN i = 5 THEN 1 ELSE 0 END) FROM r",
			"SELECT SUM(CASE WHEN i = 5 THEN j END), COUNT(*) FROM r",
			"SELECT SUM(CASE WHEN i = 5 THEN 1 END), SUM(CASE WHEN i = 6 THEN 1 END) FROM r",
			"SELECT i, SUM(CASE WHEN j = 5 THEN 1 ELSE 0 END) FROM r GROUP BY i" })
	void leavesAggregatesThatNeedEveryRow(String sql) {
		assertThat(StructureRule.simplify(SelectParser.parse(sql).select(), Map.of("r", table(Engine.MYSQL)))).isEmpty();
	}

	/** 식 인덱스는 두 DB에서 만들어지고, 만든 뒤에도 같은 행을 고른다. */
	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			BOTH  | TRIM(LEADING '0' FROM s) = '1'
			BOTH  | REPLACE(s, '-', '') = 'AB1'
			BOTH  | RIGHT(s, 2) IN ('-1', 'BC')
			BOTH  | SUBSTR(s, 3) = '-1'
			BOTH  | UPPER(s) = UPPER((SELECT s FROM r WHERE id = 3))
			MYSQL | CONCAT(s, ' ') = 'AB '
			""")
	void createsExpressionIndexThatKeepsRows(String engines, String condition) throws Exception {
		String sql = "SELECT id FROM r WHERE " + condition;
		Measurement current = mock(Measurement.class);
		when(current.getPlan()).thenReturn(List.of(new PlanRow("SIMPLE", "r", "ALL", null, null, 6000L, 10.0, "Using where")));
		for (Engine engine : engines.equals("BOTH") ? List.of(Engine.MYSQL, Engine.POSTGRES) : List.of(Engine.valueOf(engines))) {
			Map<String, TableInfo> schema = Map.of("r", table(engine));
			AdvisorInput input = new AdvisorInput(engine.read(sql), schema, null, current, null);
			Draft draft = FunctionIndexRule.advise(input, Optional.empty(), QueryShapeAnalyzer.analyze(SelectParser.parse(input.sql()).select(), schema)).orElseThrow();
			assertThat(new SuggestionGuard().indexedTable(draft.ddl())).isEqualTo("r");
			List<Integer> before = ids(engine, sql);
			execute(CONNECTIONS.get(engine), engine.write(draft.ddl()));
			try {
				assertThat(ids(engine, sql)).as(draft.ddl()).isEqualTo(before).isNotEmpty();
			}
			finally {
				String name = draft.ddl().split("`")[1];
				execute(CONNECTIONS.get(engine), "DROP INDEX " + name + (engine == Engine.MYSQL ? " ON r" : ""));
			}
		}
	}

	private static String simplified(Engine engine, String sql) {
		Select select = SelectParser.parse(engine.read(sql)).select();
		if (StructureRule.simplify(select, Map.of("r", table(engine))).isEmpty()) {
			return engine.write(OrRule.unionAcrossJoin(select, Map.of("r", table(engine))).map(OrRule.Union::sql).orElseThrow());
		}
		return engine.write(select.toString());
	}

	private static List<String> rows(Engine engine, String sql) throws Exception {
		List<String> found = new ArrayList<>();
		try (Statement statement = CONNECTIONS.get(engine).createStatement(); ResultSet rows = statement.executeQuery(sql)) {
			while (rows.next()) {
				StringBuilder row = new StringBuilder();
				for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++) {
					row.append(rows.getString(i)).append(',');
				}
				found.add(row.toString());
			}
		}
		return found;
	}

	private static TableInfo table(Engine engine) {
		return new TableInfo("r", 6000, COLUMNS, List.of(new IndexInfo("r", "PRIMARY", true, List.of("id")), new IndexInfo("r", "ri", false, List.of("i"))), Map.of(), engine == Engine.MYSQL,
				engine == Engine.MYSQL ? Set.of("s", "c") : Set.of());
	}

	/** 상관 서브쿼리 안의 조건은 바깥 컬럼의 타입까지 알아야 풀 수 있다. */
	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			MYSQL    | SELECT o.id FROM r o WHERE o.id < 60 AND EXISTS (SELECT 1 FROM r x WHERE x.i + 0 = o.j)
			POSTGRES | SELECT o.id FROM r o WHERE o.id < 60 AND EXISTS (SELECT 1 FROM r x WHERE x.i + 0 = o.j)
			MYSQL    | SELECT o.id FROM r o WHERE o.id < 60 AND EXISTS (SELECT 1 FROM r x WHERE CONCAT(x.i, '') = CONCAT(o.j, ''))
			""")
	void keepsRowsWhenCorrelatedConditionIsUnwrapped(Engine engine, String sql) throws Exception {
		Select select = SelectParser.parse(engine.read(sql)).select();

		assertThat(RewriteRule.unwrap(select, Map.of("r", table(engine)))).isNotEmpty();

		assertThat(ids(engine, engine.write(select.toString()))).isEqualTo(ids(engine, sql)).isNotEmpty();
	}

	private static void check(Engine engine, String line) throws Exception {
		TableInfo table = table(engine);
		String sql = "SELECT id FROM r WHERE " + line.substring(1).strip();
		Select select = SelectParser.parse(engine.read(sql)).select();
		List<String> changes = RewriteRule.unwrap(select, Map.of("r", table));
		if (line.startsWith("-")) {
			assertThat(changes).isEmpty();
			return;
		}
		assertThat(changes).as("바꿔야 하는 조건").isNotEmpty();
		String rewritten = engine.write(select.toString());
		assertThat(RewriteRule.unwrap(SelectParser.parse(engine.read(rewritten)).select(), Map.of("r", table))).as("한 번 더 바꾸지 않는다: " + rewritten).isEmpty();
		List<Integer> before = ids(engine, sql);
		assertThat(ids(engine, rewritten)).as(rewritten).isEqualTo(before);
		if (engine == Engine.MYSQL) {
			// 뒤의 빈칸을 무시하는 예전 콜레이션
			assertThat(ids(engine, rewritten.replace("FROM r ", "FROM padded "))).as("예전 콜레이션: " + rewritten).isEqualTo(ids(engine, sql.replace("FROM r ", "FROM padded ")));
		}
		assertThat(before).as("한 행도 안 고르는 조건은 확인한 것이 없다").isNotEmpty();
	}

	private static List<Integer> ids(Engine engine, String sql) throws Exception {
		List<Integer> found = new ArrayList<>();
		try (Statement statement = CONNECTIONS.get(engine).createStatement(); ResultSet rows = statement.executeQuery(sql + " ORDER BY id")) {
			while (rows.next()) {
				found.add(rows.getInt(1));
			}
		}
		return found;
	}

	private static void execute(Connection connection, String sql) throws Exception {
		try (Statement statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

}
