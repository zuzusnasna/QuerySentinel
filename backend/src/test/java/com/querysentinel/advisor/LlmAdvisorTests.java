package com.querysentinel.advisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.querysentinel.advisor.ollama.LlmException;
import com.querysentinel.advisor.ollama.OllamaClient;
import com.querysentinel.common.QsProperties;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.MeasuredValues;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.TableInfo;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class LlmAdvisorTests {

	private static final JsonMapper JSON = new JsonMapper();

	private static final Map<String, TableInfo> SCHEMA = Map.of("orders",
			new TableInfo("orders", 1000, Map.of("id", "bigint", "user_id", "bigint", "status", "varchar"),
					List.of(new IndexInfo("orders", "PRIMARY", true, List.of("id")))));

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			CREATE INDEX x ON orders (user_id, Status DESC);             | (`user_id`, `status` DESC)
			ALTER TABLE `orders` ADD INDEX x (`user_id` ASC, status(10)) | (`user_id`, `status`(10))
			CREATE UNIQUE INDEX x ON orders (user_id)                    | (`user_id`)
			""")
	void indexIsWrittenTheSameWayAsRules(String statement, String columns) throws Exception {
		assertThat(ask("INDEX", statement).draft().ddl()).startsWith("CREATE INDEX `idx_orders_user_id").endsWith(" ON `orders` " + columns);
	}

	@Test
	void missingStatementIsNotFix() throws Exception {
		assertThat(ask("REWRITE", " ").draft()).isNull();
	}

	@Test
	void indexOnColumnOfAnotherTableNamesTheRightColumns() throws Exception {
		assertThat(ask("INDEX", "CREATE INDEX x ON orders (user_id, depot_id)").message()).contains("depot_id", "ON `orders` (`user_id`)입니다");
	}

	@Test
	void sameQueryIsNotFix() throws Exception {
		assertThat(ask("REWRITE", "select id from `orders`  where user_id = 1;").draft()).isNull();
	}

	@Test
	void cacheAnswerIsQuestionedOnceWhenMostRowsAreWasted() throws Exception {
		assertThat(ask("CACHE", "", measured(1000, 5), List.of()).gaveUp()).isFalse();
		assertThat(ask("CACHE", "", measured(1000, 300), List.of()).gaveUp()).isTrue();
	}

	@Test
	void queryThatReturnsWhatItReadsIsNotAsked() throws Exception {
		LlmAdvisor.Answer answer = ask("INDEX", "CREATE INDEX x ON orders (user_id)", measured(1000, 900), List.of());
		assertThat(answer.gaveUp()).isTrue();
		assertThat(answer.content()).isNull();
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SELECT id FROM orders WHERE YEAR(paid_at) = 2026 AND MONTH(paid_at) = 3        | YEAR(paid_at) and MONTH(paid_at) hides column orders.paid_at
			SELECT id FROM orders WHERE IFNULL(user_id, 0) = 5                            | that comparison is the whole condition
			SELECT id FROM orders WHERE COALESCE(user_id, 0) < 5                          | write (bare comparison OR user_id IS NULL)
			SELECT id FROM orders WHERE LEFT(status, 2) = 'ab'                            | status LIKE 'abc%'
			SELECT id FROM orders WHERE status REGEXP 'a.*b'                              | recommend caching.
			SELECT id FROM orders ORDER BY user_id * 2                                    | ORDER BY sorts by a value calculated
			SELECT id FROM orders WHERE user_id = 5 ORDER BY status DESC, paid_at         | exactly as status DESC, paid_at ASC
			SELECT user_id, COUNT(*) FROM orders WHERE status = 'b' GROUP BY user_id      | Put status first and user_id after it
			SELECT id FROM orders WHERE (user_id, status) IN ((1, 'a'), (2, 'b'))         | compared with = or IN: user_id, status
			SELECT id FROM orders WHERE (paid_at, id) < ('2026-01-01', 7) LIMIT 5         | REWRITE it as paid_at <= '2026-01-01' AND (paid_at < '2026-01-01' OR (paid_at = '2026-01-01' AND id < 7))
			SELECT u.id FROM users u WHERE (SELECT COUNT(*) FROM orders o WHERE o.user_id = u.id) > 0 | comparison with EXISTS (SELECT 1 FROM orders o WHERE o.user_id = u.id)
			SELECT u.id FROM users u WHERE (SELECT COUNT(*) FROM orders o WHERE o.user_id = u.id) = 0 | NOT EXISTS (SELECT 1
			SELECT x.id FROM (SELECT id FROM orders UNION ALL SELECT id FROM users) x ORDER BY x.id LIMIT 20 OFFSET 5 | LIMIT 25) UNION ALL
			SELECT z.id FROM (SELECT id, user_id, ROW_NUMBER() OVER (PARTITION BY user_id ORDER BY paid_at) AS n FROM orders) z WHERE z.user_id = 3 AND z.n = 1 | ORDER BY columns of the window (paid_at)
			SELECT id FROM orders WHERE DATEDIFF('2026-05-05', paid_at) < 3               | do not work out the dates yourself
			SELECT id FROM orders WHERE ABS(DATEDIFF(paid_at, '2026-05-05')) <= 3         | ABS(DATEDIFF(col, D)) <= n means
			SELECT id FROM orders WHERE ABS(amount - 50) < 3                              | ABS(col - c) <= n means col BETWEEN c - n AND c + n
			SELECT id FROM orders WHERE paid_at + INTERVAL 3 DAY > '2026-05-05'           | opposite INTERVAL
			SELECT id FROM orders WHERE paid_at + INTERVAL 3 DAY > '2026-05-05'           | same as paid_at > '2026-05-05' - INTERVAL 3 DAY
			SELECT id FROM orders WHERE DATE_SUB(paid_at, INTERVAL 2 HOUR) <= NOW()       | same as paid_at <= NOW() + INTERVAL 2 HOUR
			SELECT id FROM orders WHERE DATE(paid_at) IN ('2026-05-05', '2026-05-06', '2026-12-31') | same as (paid_at >= '2026-05-05' AND paid_at < '2026-05-07' OR paid_at >= '2026-12-31' AND paid_at < '2027-01-01')
			SELECT id FROM orders WHERE TIMESTAMPDIFF(HOUR, paid_at, NOW()) < 48          | same as paid_at > NOW() - INTERVAL 48 HOUR
			SELECT id FROM orders WHERE TIMESTAMPDIFF(HOUR, paid_at, NOW()) <= 48         | same as paid_at > NOW() - INTERVAL 49 HOUR
			SELECT id FROM orders WHERE TIMESTAMPDIFF(MINUTE, '2026-05-05', paid_at) >= 10 | same as paid_at >= '2026-05-05' + INTERVAL 10 MINUTE
			SELECT id FROM orders WHERE UNIX_TIMESTAMP('2026-05-05 08:00:00') - UNIX_TIMESTAMP(paid_at) < 7200 | same as paid_at > '2026-05-05 08:00:00' - INTERVAL 7200 SECOND
			SELECT id FROM orders WHERE UNIX_TIMESTAMP(paid_at) >= UNIX_TIMESTAMP() - 3600 * 24 | hides column orders.paid_at
			SELECT id FROM orders WHERE UNIX_TIMESTAMP(paid_at) >= UNIX_TIMESTAMP() - 3600 | same as paid_at >= NOW() - INTERVAL 3600 SECOND
			SELECT id FROM orders WHERE UNIX_TIMESTAMP() - 60 <= UNIX_TIMESTAMP(paid_at)  | same as paid_at >= NOW() - INTERVAL 60 SECOND
			SELECT id FROM orders WHERE UNIX_TIMESTAMP(paid_at) BETWEEN 1700000000 AND 1700003600 | same as paid_at >= FROM_UNIXTIME(1700000000) AND paid_at <= FROM_UNIXTIME(1700003600)
			SELECT id FROM orders WHERE TO_DAYS(NOW()) - TO_DAYS(paid_at) <= 1            | same as paid_at >= DATE(NOW()) - INTERVAL 1 DAY
			SELECT id FROM orders WHERE TO_DAYS(paid_at) = TO_DAYS('2026-05-05')          | same as paid_at >= DATE('2026-05-05') AND paid_at < DATE('2026-05-05') + INTERVAL 1 DAY
			SELECT id FROM orders WHERE YEARWEEK(paid_at, 1) = 202615 | same as paid_at >= '2026-04-06' AND paid_at < '2026-04-13'
			SELECT id FROM orders WHERE YEARWEEK(paid_at) = 202615    | same as paid_at >= '2026-04-12' AND paid_at < '2026-04-19'
			SELECT id FROM orders WHERE YEARWEEK(paid_at, 3) = 202553 | (>= start AND < end)
			SELECT id FROM orders WHERE user_id = 3 AND meta->>'$.src' = 'a' | add an index on orders (user_id) only
			SELECT id FROM orders WHERE status REGEXP '^AB-1'                             | same as status LIKE 'AB-1%'
			SELECT id FROM orders WHERE user_id = 3 AND kind                              | compared with = or IN: user_id; range: kind
			SELECT id FROM orders WHERE user_id IN (SELECT id FROM users WHERE name = 'a') | Add an index on orders (user_id)
			SELECT id FROM orders WHERE paid_at = (SELECT MAX(paid_at) FROM orders)       | Add an index on orders (paid_at)
			SELECT x.id FROM (SELECT o.id, ROW_NUMBER() OVER (ORDER BY o.paid_at DESC, o.id) AS n FROM orders o WHERE o.user_id = 3) x WHERE x.n <= 10 | FROM orders o WHERE o.user_id = 3 ORDER BY o.paid_at DESC, o.id LIMIT 10
			SELECT id, status FROM orders ORDER BY amount DESC, id LIMIT 20 OFFSET 50000  | FROM orders JOIN (SELECT orders.id FROM orders ORDER BY amount DESC, id LIMIT 20 OFFSET 50000) page ON page.id = orders.id
			SELECT o.id, u.id FROM orders o JOIN users u ON u.id = o.user_id ORDER BY o.paid_at DESC LIMIT 5 | just the ORDER BY columns (paid_at DESC)
			SELECT id FROM orders WHERE INSTR(status, 'a') > 0                            | matches values scattered over the whole column orders.status, so neither an index nor a rewrite can find them; recommend caching.
			SELECT id FROM orders WHERE id % 7 = 3                                        | recommend caching.
			SELECT AVG(LENGTH(meta)) FROM orders                                          | which an index cannot store; recommend caching.
			SELECT id FROM orders WHERE user_id > 5 AND paid_at > '2026-01-01'            | start with the one whose condition keeps the fewest rows
			SELECT id FROM orders WHERE meta->>'$.kind' = 'a'                             | generated column orders.kind
			SELECT status, COUNT(*) FROM orders WHERE amount > 5 GROUP BY status          | uses just amount, status
			SELECT id FROM orders WHERE user_id IN (1, 2) AND paid_at > '2026-01-01'      | compared with = or IN: user_id; range: paid_at
			SELECT o.id FROM orders o JOIN users u ON u.id = o.user_id WHERE u.name = 'a' OR o.status = 'b' | whole clause FROM orders o JOIN users u ON u.id = o.user_id,
			SELECT 1 FROM (SELECT o.id FROM orders o JOIN users u ON u.id = o.user_id WHERE u.name = 'a' OR o.status = 'b') x | whole clause FROM ... JOIN ... of the original query
			SELECT o.id FROM orders o JOIN users u ON o.status = u.id                     | condition as o.status = CAST(u.id AS CHAR)
			SELECT id FROM orders WHERE status = (SELECT u.id FROM users u WHERE u.name = 'a') | condition as orders.status = (SELECT CAST(u.id AS CHAR) FROM users u WHERE u.name = 'a')
			""")
	void hintsNameTheCause(String sql, String expected) {
		Map<String, TableInfo> schema = Map.of("orders",
				new TableInfo("orders", 100_000, Map.of("id", "bigint", "user_id", "bigint", "status", "varchar", "paid_at", "datetime", "amount", "int", "kind", "varchar", "meta", "json"),
						List.of(new IndexInfo("orders", "PRIMARY", true, List.of("id")), new IndexInfo("orders", "idx_amount", false, List.of("amount"))), Map.of("kind", "json_unquote(json_extract(`meta`,_utf8mb4\\'$.kind\\'))"), true),
				"users", new TableInfo("users", 100_000, Map.of("id", "bigint", "name", "varchar"), List.of()));
		PlanRow scan = new PlanRow("SIMPLE", sql.contains(" o ") ? "o" : "orders", "ALL", null, null, 100_000L, 10.0, "Using where");
		assertThat(String.join("\n", LlmHints.diagnose(sql, schema, List.of(scan)))).contains(expected);
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			SELECT id FROM orders ORDER BY DATE(paid_at) DESC, paid_at DESC, id LIMIT 5   | with ORDER BY paid_at DESC, id
			SELECT id FROM orders ORDER BY UNIX_TIMESTAMP(paid_at) DESC LIMIT 5           | with ORDER BY paid_at DESC
			SELECT id FROM orders ORDER BY amount + 10 LIMIT 5                            | with ORDER BY amount
			SELECT id FROM orders ORDER BY DATE(paid_at) DESC, id LIMIT 5                 | ORDER BY sorts by a value calculated
			SELECT id FROM orders ORDER BY DATE(paid_at) DESC, paid_at LIMIT 5            | ORDER BY sorts by a value calculated
			SELECT id FROM orders ORDER BY status + 0 LIMIT 5                             | ORDER BY sorts by a value calculated
			SELECT id FROM orders WHERE amount = 3 ORDER BY YEAR(paid_at), paid_at LIMIT 5 | with ORDER BY paid_at
			""")
	void calculatedOrderIsReplacedOnlyWhenColumnKeepsIt(String sql, String expected) {
		Map<String, TableInfo> schema = Map.of("orders", new TableInfo("orders", 100_000,
				Map.of("id", "bigint", "status", "varchar", "paid_at", "datetime", "amount", "int"),
				List.of(new IndexInfo("orders", "idx_paid", false, List.of("paid_at")), new IndexInfo("orders", "idx_status", false, List.of("status")),
						new IndexInfo("orders", "idx_amount", false, List.of("amount", "paid_at")))));
		PlanRow scan = new PlanRow("SIMPLE", "orders", "ALL", null, null, 100_000L, 100.0, "Using filesort");
		assertThat(String.join("\n", LlmHints.diagnose(sql, schema, List.of(scan)))).contains(expected);
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			date_trunc('day', paid_at) = '2026-05-17'                     | paid_at >= '2026-05-17' AND paid_at < '2026-05-18'
			date_trunc('month', paid_at) >= timestamptz '2026-05-01'      | paid_at >= '2026-05-01'
			date_trunc('month', paid_at) <= '2026-05-01'                  | paid_at < '2026-06-01'
			date_trunc('week', paid_at) = '2026-05-18'                    | paid_at >= '2026-05-18' AND paid_at < '2026-05-25'
			date_trunc('hour', paid_at) = '2026-05-17 10:00:00'           | paid_at >= '2026-05-17 10:00:00' AND paid_at < '2026-05-17 11:00:00'
			date_trunc('month', paid_at) = date_trunc('month', now())     | paid_at >= date_trunc('month', now()) AND paid_at < date_trunc('month', now()) + INTERVAL '1 month'
			paid_at::date = CURRENT_DATE                                  | paid_at >= CURRENT_DATE AND paid_at < CURRENT_DATE + INTERVAL '1 day'
			paid_at::date BETWEEN '2026-02-14' AND '2026-02-16'           | paid_at >= '2026-02-14' AND paid_at < '2026-02-17'
			to_char(paid_at, 'YYYY-MM-DD') = '2026-04-15'                 | paid_at >= '2026-04-15' AND paid_at < '2026-04-16'
			to_char(paid_at, 'YYYYMM') = '202603'                         | paid_at >= '2026-03-01' AND paid_at < '2026-04-01'
			to_char(paid_at, 'YYYY-MM-DD HH24') = '2026-04-15 09'         | paid_at >= '2026-04-15 09:00:00' AND paid_at < '2026-04-15 10:00:00'
			extract(year FROM paid_at) = 1961                             | paid_at >= '1961-01-01' AND paid_at < '1962-01-01'
			date_part('year', born_on) = 1961                             | born_on >= '1961-01-01' AND born_on < '1962-01-01'
			paid_at + INTERVAL '7 days' > '2026-12-19'                    | paid_at > '2026-12-12'
			born_on + 30 > date '2026-12-28'                              | born_on > '2026-11-28'
			born_on - 5 <= '2024-02-27'                                   | born_on <= '2024-03-03'
			born_on + INTERVAL '36 hours' > '2026-12-28'                  | born_on > TIMESTAMP '2026-12-28' - INTERVAL '36 hours'
			extract(epoch FROM (timestamp '2026-12-13 08:00:00' - paid_at)) < 7200 | paid_at > '2026-12-13 06:00:00'
			now() - paid_at < INTERVAL '2 hours'                          | paid_at > now() - INTERVAL '2 hours'
			paid_at - now() >= INTERVAL '2 hours'                         | paid_at >= now() + INTERVAL '2 hours'
			extract(epoch FROM (now() - paid_at)) / 3600 <= 12            | paid_at >= now() - INTERVAL '43200 seconds'
			CURRENT_DATE - born_on < 7                                    | born_on > CURRENT_DATE - 7
			id::text = '43210'                                            | id = 43210
			""")
	void postgresConditionIsGivenInExactForm(String condition, String same) {
		assertThat(postgresHints(condition)).containsIgnoringCase("is exactly the same as " + same + ". REWRITE");
	}

	/** 뜻이 달라질 수 있으면 바꾸는 방법을 알려 주지 않는다. */
	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			date_trunc('month', paid_at) = '2026-05-17'
			date_trunc('week', paid_at) = '2026-05-17'
			to_char(paid_at, 'YYYY-MM') = '2026-5'
			to_char(paid_at, 'MM-DD') = '05-05'
			paid_at + INTERVAL '1 month' > '2026-12-19'
			extract(epoch FROM (now() - paid_at)) / 3600 = 12.5
			id::text = '043210'
			status::text = '43210'
			lower(status) = 'open'
			""")
	void postgresConditionThatIsNotTheSameHasNoExactForm(String condition) {
		assertThat(postgresHints(condition)).doesNotContain("is exactly the same as");
	}

	@Test
	void postgresPrefixSearchNeedsPatternIndexEvenWithOrdinaryOne() {
		Map<String, TableInfo> schema = Map.of("orders", new TableInfo("orders", 100_000, Map.of("id", "bigint", "code", "varchar"),
				List.of(new IndexInfo("orders", "idx_code", false, List.of("code"))), Map.of(), false));
		String hints = String.join("\n", LlmHints.diagnose("SELECT id FROM orders WHERE code LIKE 'AB%'", schema, List.of(new PlanRow("SIMPLE", "orders", "ALL", null, null, 100_000L, 1.0, null))));
		assertThat(hints).contains("CREATE INDEX on orders (code) with that column alone").doesNotContain("idx_code exists");
	}

	/** 해마다 되풀이되는 월, 일은 한 구간으로 바꿀 수 없다. */
	@Test
	void postgresRepeatedDatePartIsNotRewritten() {
		assertThat(postgresHints("to_char(born_on, 'MM-DD') = '05-05'")).contains("scattered").doesNotContain("REWRITE");
		assertThat(postgresHints("extract(hour FROM paid_at) = 3")).contains("scattered").doesNotContain("REWRITE");
		assertThat(postgresHints("extract(year FROM paid_at) = 2026")).doesNotContain("scattered");
	}

	/** 바깥 컬럼에 계산을 한 값과 비교해도 안쪽 컬럼의 인덱스로 찾을 수 있다. */
	@Test
	void columnComparedWithCalculatedOuterColumnNeedsIndex() {
		Map<String, TableInfo> schema = Map.of("orders", new TableInfo("orders", 100_000, Map.of("id", "bigint"), List.of(), Map.of(), false),
				"shipments", new TableInfo("shipments", 100_000, Map.of("order_ref", "bigint"), List.of(), Map.of(), false));
		assertThat(String.join("\n", LlmHints.diagnose("SELECT o.id FROM orders o WHERE NOT EXISTS (SELECT 1 FROM shipments s WHERE s.order_ref = o.id + 500000)", schema,
				List.of(new PlanRow("SIMPLE", "s", "ALL", null, null, 100_000L, 100.0, null))))).contains("order_ref");
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			CASE WHEN id = 7 THEN 1 ELSE 0 END = 1                        | id = 7
			(CASE WHEN id = 7 THEN 'mine' ELSE 'other' END) = 'mine'      | id = 7
			CASE WHEN id > 7 THEN 1 END = 1                               | id > 7
			CASE WHEN id = 7 OR id = 9 THEN 1 ELSE 0 END = 1              | (id = 7 OR id = 9)
			""")
	void caseThatOnlyRepeatsConditionIsUnwrapped(String condition, String same) {
		assertThat(postgresHints(condition)).contains("is exactly the same as " + same + ". REWRITE");
	}

	/** NULL인 행이 ELSE로 가므로, ELSE의 값을 고르면 조건을 뒤집은 것과 다르다. */
	@ParameterizedTest
	@ValueSource(strings = { "CASE WHEN id = 7 THEN 1 ELSE 0 END = 0", "CASE WHEN id = 7 THEN 1 ELSE 1 END = 1", "CASE WHEN id = 7 THEN 1 WHEN id = 8 THEN 1 ELSE 0 END = 1" })
	void otherCaseIsNotUnwrapped(String condition) {
		assertThat(postgresHints(condition)).doesNotContain("is exactly the same as");
	}

	@Test
	void subqueryOffsetZeroAndSelectedExistsAreExplained() {
		Map<String, TableInfo> schema = Map.of("orders", new TableInfo("orders", 100_000, Map.of("id", "bigint"), List.of(), Map.of(), false),
				"logs", new TableInfo("logs", 100_000, Map.of("order_id", "bigint", "cost", "bigint"), List.of(), Map.of(), false));
		List<PlanRow> plan = List.of(new PlanRow("SIMPLE", "l", "ALL", null, null, 100_000L, 100.0, null));
		assertThat(String.join("\n", LlmHints.diagnose("SELECT o.id, EXISTS (SELECT 1 FROM logs l WHERE l.order_id = o.id AND l.cost > 9) AS costly FROM orders o", schema, plan))).contains("order_id");
		assertThat(String.join("\n", LlmHints.diagnose("SELECT x.id FROM (SELECT id FROM orders OFFSET 0) x WHERE x.id = 1", schema, plan))).contains("delete only the words OFFSET 0");
		assertThat(String.join("\n", LlmHints.diagnose("SELECT x.id FROM (SELECT id FROM orders LIMIT 5 OFFSET 0) x WHERE x.id = 1", schema, plan))).doesNotContain("delete only the words");
	}

	private static String postgresHints(String condition) {
		Map<String, TableInfo> schema = Map.of("orders", new TableInfo("orders", 100_000,
				Map.of("id", "bigint", "status", "varchar", "paid_at", "timestamp", "born_on", "date"),
				List.of(new IndexInfo("orders", "PRIMARY", true, List.of("id")), new IndexInfo("orders", "idx_paid", false, List.of("paid_at"))), Map.of(), false));
		return String.join("\n", LlmHints.diagnose("SELECT id FROM orders WHERE " + condition, schema,
				List.of(new PlanRow("SIMPLE", "orders", "ALL", null, null, 100_000L, 1.0, "Using where"))));
	}

	@Test
	void postgresQuestionAndAnswerUsePostgresSyntax() throws Exception {
		Map<String, TableInfo> schema = Map.of("orders", new TableInfo("orders", 1000, Map.of("id", "bigint", "code", "varchar", "paid", "tinyint"),
				List.of(new IndexInfo("orders", "idx_code", false, List.of("code"))), Map.of(), false));
		QsProperties properties = properties("http://127.0.0.1:1");
		List<String> asked = new ArrayList<>();
		String[] reply = { "CREATE INDEX CONCURRENTLY x ON orders USING btree (\"code\")" };
		OllamaClient fake = new OllamaClient(properties, JSON) {
			@Override
			public String chat(List<Message> messages, JsonNode format) {
				asked.add(messages.getLast().content());
				return JSON.writeValueAsString(Map.of("type", reply[0].startsWith("CREATE") ? "INDEX" : "REWRITE", "statement", reply[0]));
			}
		};
		LlmAdvisor advisor = new LlmAdvisor(fake, JSON);
		String sql = "SELECT `id` FROM orders WHERE code LIKE 'AB%'";
		assertThat(advisor.ask(sql, schema, measured(1000, 5), List.of()).draft().ddl()).endsWith("ON `orders` (`code` text_pattern_ops)");
		assertThat(asked.getFirst()).contains("PostgreSQL", "SELECT \"id\" FROM orders", "paid BOOLEAN").doesNotContain("SELECT `id`");

		reply[0] = "SELECT \"id\" FROM orders WHERE code >= 'AB'";
		assertThat(advisor.ask(sql, schema, measured(1000, 5), List.of()).draft().rewrittenSql()).isEqualTo("SELECT `id` FROM orders WHERE code >= 'AB'");
		String newest = "SELECT id FROM orders ORDER BY paid DESC NULLS LAST LIMIT 5";
		reply[0] = "CREATE INDEX x ON orders (paid DESC NULLS LAST)";
		String ddl = advisor.ask(newest, schema, measured(1000, 5), List.of()).draft().ddl();
		assertThat(ddl).endsWith("(`paid` DESC NULLS LAST)");
		assertThat(new SuggestionGuard().check(newest, ddl, null)).isNull();
		reply[0] = "CREATE INDEX x ON orders (paid ASC NULLS LAST)";
		assertThat(advisor.ask(newest, schema, measured(1000, 5), List.of()).draft().ddl()).endsWith("(`paid`)");
		reply[0] = "SELECT id FROM orders WHERE code >= $$AB$$";
		assertThat(advisor.ask(sql, schema, measured(1000, 5), List.of()).draft()).isNull();
	}

	@Test
	void unusedColumnsOfWideTableAreOmitted() throws Exception {
		Map<String, String> columns = new HashMap<>(Map.of("id", "bigint", "user_id", "bigint"));
		IntStream.range(0, 300).forEach(i -> columns.put("extra_" + i, "varchar"));
		List<String> asked = new ArrayList<>();
		QsProperties properties = properties("http://127.0.0.1:1");
		OllamaClient fake = new OllamaClient(properties, JSON) {
			@Override
			public String chat(List<Message> messages, JsonNode format) {
				asked.add(messages.getLast().content());
				return "{}";
			}
		};
		new LlmAdvisor(fake, JSON).ask("SELECT id, extra_7 FROM orders WHERE user_id = 1",
				Map.of("orders", new TableInfo("orders", 1000, columns, List.of())), measured(1000, 5), List.of());
		assertThat(asked.getFirst()).contains("user_id BIGINT", "extra_7 VARCHAR", "299 columns").doesNotContain("extra_8");
	}

	@ParameterizedTest
	@CsvSource({ "127.0.0.1, true", "::1, true", "172.18.0.3, true", "192.168.0.10, true", "fd00::1, true", "8.8.8.8, false",
			"169.254.169.254, false", "2001:4860:4860::8888, false", "0.0.0.0, false" })
	void onlyPrivateAddressesAreAllowed(String address, boolean allowed) throws Exception {
		assertThat(OllamaClient.isPrivate(InetAddress.getByName(address))).isEqualTo(allowed);
	}

	@Test
	void publicAddressIsRefusedBeforeSending() {
		OllamaClient client = new OllamaClient(properties("http://8.8.8.8:11434"), JSON);
		assertThatThrownBy(() -> client.chat(List.of(), JSON.createObjectNode())).hasMessageContaining("사설망");
	}

	@ParameterizedTest
	@CsvSource({ "200, not json, 읽지 못했습니다", "400, {}, 길이를 넘었을", "404, {}, 모델이 없습니다", "500, {}, HTTP 500", "0, {}, 안에 답하지 않았습니다" })
	void brokenOllamaIsExplained(int status, String body, String expected) throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/api/show", exchange -> respond(exchange, 200, "{}"));
		server.createContext("/api/chat", exchange -> {
			if (status > 0) {
				respond(exchange, status, body);
			}
		});
		server.start();
		try {
			OllamaClient client = new OllamaClient(properties("http://127.0.0.1:" + server.getAddress().getPort()), JSON);
			assertThatThrownBy(() -> client.chat(List.of(), JSON.createObjectNode())).isInstanceOf(LlmException.class).hasMessageContaining(expected);
		}
		finally {
			server.stop(0);
		}
	}

	private static void respond(HttpExchange exchange, int status, String body) throws IOException {
		exchange.sendResponseHeaders(status, body.length());
		exchange.getResponseBody().write(body.getBytes(StandardCharsets.UTF_8));
		exchange.close();
	}

	private static LlmAdvisor.Answer ask(String type, String statement) throws Exception {
		return ask(type, statement, measured(1000, 5), List.of());
	}

	private static LlmAdvisor.Answer ask(String type, String statement, Measurement current, List<LlmAttempt> attempts) throws Exception {
		QsProperties properties = properties("http://127.0.0.1:1");
		OllamaClient fake = new OllamaClient(properties, JSON) {
			@Override
			public String chat(List<Message> messages, JsonNode format) {
				return JSON.writeValueAsString(Map.of("type", type, "statement", statement));
			}
		};
		return new LlmAdvisor(fake, JSON).ask("SELECT id FROM orders WHERE user_id = 1", SCHEMA, current, attempts);
	}

	private static Measurement measured(long examined, long returned) {
		PlanRow scan = new PlanRow("SIMPLE", "orders", "ALL", null, null, 1000L, 10.0, "Using where");
		return new Measurement(1L, Measurement.Kind.CURRENT, new MeasuredValues(5, examined, returned, List.of(scan), null, List.of(), 1));
	}

	private static QsProperties properties(String url) {
		return new QsProperties(null, null, null, null, null, null, null, null, new QsProperties.Llm(true, url, "m", 1));
	}

}
