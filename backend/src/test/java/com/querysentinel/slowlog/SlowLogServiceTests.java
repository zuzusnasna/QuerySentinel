package com.querysentinel.slowlog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.Engine;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.team.TeamDatabase;
import com.querysentinel.team.TeamDatabases;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SlowLogServiceTests {

	private final QueryService queries = mock();

	private final TeamDatabases databases = mock();

	private final SlowLogService service = new SlowLogService(queries, databases);

	@BeforeEach
	void team() {
		when(databases.of(1)).thenReturn(new TeamDatabase(null, "shop", null));
		when(databases.engine(1)).thenReturn(Engine.MYSQL);
	}

	@Test
	void groupsSameShapeAndOrdersByTotalTime() throws IOException {
		String log = """
				/usr/sbin/mysqld, Version: 8.4.0 (MySQL Community Server - GPL). started with:
				Tcp port: 3306  Unix socket: /var/run/mysqld/mysqld.sock
				Time                 Id Command    Argument
				"""
				+ entry("use shop;", 0.1, 100, "SELECT id FROM orders WHERE user_id = 12 AND kind IN (1, 2)")
				+ entry("", 0.3, 300, "SELECT id\nFROM orders  WHERE user_id = 99 /* web */ AND kind IN (1,2,3) -- tail")
				+ entry("", 0.35, 10, "SELECT name FROM users WHERE id = 1")
				+ entry("", 9, 10, "UPDATE users SET name = 'x' WHERE id = 1")
				+ entry("use other;", 0.01, 1, "SELECT name FROM users WHERE id = 1");

		SlowLogService.Result result = read(log);

		assertThat(result.read()).isEqualTo(5);
		assertThat(result.notSelect()).isEqualTo(1);
		assertThat(result.groups()).hasSize(3);
		SlowLogService.Group orders = result.groups().getFirst();
		assertThat(orders.sql()).isEqualTo("SELECT id FROM orders WHERE user_id = ? AND kind IN (?,?,?)");
		assertThat(orders.params()).extracting(param -> param.value().toString()).containsExactly("99", "1", "2", "3");
		assertThat(orders.count()).isEqualTo(2);
		assertThat(orders.totalMs()).isBetween(399.9, 400.1);
		assertThat(orders.maxMs()).isEqualTo(300);
		assertThat(orders.avgRows()).isEqualTo(200);
		assertThat(result.groups()).extracting(SlowLogService.Group::otherSchema).containsExactly(false, false, true);
	}

	@Test
	void personalValuesNeverLeaveTheServer() throws IOException {
		SlowLogService.Result result = read(entry("use shop;", 1, 1,
				"SELECT id FROM users WHERE email = 'kim@example.com' AND name = \"O'Neil \\\" x\" AND phone = 1012345678"
						+ " AND memo = 'it''s' AND created_at >= '2026-01-02 03:04:05' AND DATE_FORMAT(created_at, '%Y-%m') = '2026-01'"
						+ " AND grade = 3 /* user=lee@example.com */"));

		assertThat(result.toString()).doesNotContain("kim", "Neil", "1012345678", "it's", "lee@");
		assertThat(result.groups()).singleElement().satisfies(group -> {
			assertThat(group.params()).extracting(QueryShape.Param::masked)
				.containsExactly(true, true, true, true, false, false, true, false);
			assertThat(group.params()).extracting(QueryShape.Param::type)
				.containsExactly("text", "text", "number", "text", "text", "text", "text", "number");
		});
	}

	@ParameterizedTest
	@ValueSource(strings = { "SELECT id FROM t WHERE a = 0xABCD", "SELECT id FROM t WHERE a = x'AB'",
			"SELECT id FROM t WHERE a = _binary 'ab'", "SELECT /*+ NO_INDEX(t) */ id FROM t", "SELECT id FROM t WHERE a = 'open",
			"SELECT id FROM t FOR UPDATE", "SELECT id FROM other.t", "SELECT SLEEP(1) FROM t", "SELECT 1" })
	void queriesThatCannotBeMonitoredAreCountedNotShown(String sql) throws IOException {
		SlowLogService.Result result = read(entry("use shop;", 1, 1, sql));
		assertThat(result.unsupported()).isEqualTo(1);
		assertThat(result.groups()).isEmpty();
	}

	@Test
	void namesWithDigitsAreNotValues() {
		QueryShape shape = QueryShape.of("SELECT t1.c2, `a 1`.`b2`, 1.5, .5, -3 FROM t1 WHERE 한글1 = 1e3 LIMIT 10;");
		assertThat(shape.sql()).isEqualTo("SELECT t1.c2, `a 1`.`b2`, ?, ?, -? FROM t1 WHERE 한글1 = ? LIMIT ?");
	}

	@Test
	void alreadyMonitoredQueryIsMarked() throws IOException {
		MonitoredQuery query = mock();
		when(query.getId()).thenReturn(7L);
		when(query.getName()).thenReturn("회원");
		when(query.getSqlText()).thenReturn("SELECT name  FROM users\nWHERE id = ?");
		when(queries.findAll(1)).thenReturn(List.of(query));
		assertThat(read(entry("use shop;", 1, 1, "SELECT name FROM users WHERE id = 5")).groups()).singleElement()
			.satisfies(group -> assertThat(group.registeredId()).isEqualTo(7));
	}

	@Test
	void wrongOrHugeFileIsRejected() {
		assertThatThrownBy(() -> read("hello\nworld")).isInstanceOf(ApiException.class).hasMessageContaining("찾지 못했습니다");
		InputStream endless = new InputStream() {
			@Override
			public int read() {
				return '\n';
			}
		};
		assertThatThrownBy(() -> service.read(1, endless)).isInstanceOf(ApiException.class).hasMessageContaining("50MB");
	}

	private SlowLogService.Result read(String log) throws IOException {
		return service.read(1, new ByteArrayInputStream(log.getBytes(StandardCharsets.UTF_8)));
	}

	private static String entry(String use, double seconds, long rows, String sql) {
		return "# Time: 2026-12-22T01:02:03.000000Z\n# User@Host: app[app] @  [10.0.0.1]  Id:    11\n"
				+ "# Query_time: " + seconds + "  Lock_time: 0.000002 Rows_sent: 1  Rows_examined: " + rows + "\n"
				+ (use.isEmpty() ? "" : use + "\n") + "SET timestamp=1766365323;\n" + sql + ";\n";
	}

}
