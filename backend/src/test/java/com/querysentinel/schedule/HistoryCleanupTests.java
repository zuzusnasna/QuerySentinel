package com.querysentinel.schedule;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.common.QsProperties;
import java.time.LocalDateTime;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.mysql.MySQLContainer;

/** 지우는 코드라 다른 테스트와 섞이지 않는 전용 DB에서, 남겨야 할 것과 지워야 할 것을 확인한다. */
class HistoryCleanupTests {

	private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

	private static JdbcClient jdbc;

	@BeforeAll
	static void schema() {
		MYSQL.start();
		var source = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
		Flyway.configure().dataSource(source).load().migrate();
		jdbc = JdbcClient.create(source);
	}

	@AfterAll
	static void stop() {
		MYSQL.stop();
	}

	@BeforeEach
	void empty() {
		for (String table : List.of("check_result", "measurement", "monitored_query", "audit_log")) {
			jdbc.sql("DELETE FROM " + table).update();
		}
	}

	@Test
	void onlyOldHistoryThatNothingNeedsIsDeleted() {
		long first = query("first");
		long second = query("second");
		long baseline = measurement(first, "BASELINE", 100);
		long oldCurrent = measurement(first, "CURRENT", 100);
		long recentCurrent = measurement(first, "CURRENT", 10);
		long latestCurrent = measurement(first, "CURRENT", 100);
		long sandbox = measurement(first, "SANDBOX_BEFORE", 100);
		long oldUnchecked = measurement(first, "CURRENT", 100);
		long recentUnchecked = measurement(first, "CURRENT", 10);
		check(first, baseline, oldCurrent, 100);
		long recentCheck = check(first, baseline, recentCurrent, 10);
		long latestOfFirst = check(first, baseline, latestCurrent, 100);
		// 다른 쿼리의 마지막 점검은 id가 더 작거나 커도 따로 남는다
		long otherBaseline = measurement(second, "BASELINE", 200);
		long onlyOfSecond = check(second, otherBaseline, null, 200);

		cleanup(90, 0).run();

		assertThat(ids("check_result")).containsExactly(recentCheck, latestOfFirst, onlyOfSecond);
		assertThat(ids("measurement")).containsExactly(baseline, recentCurrent, latestCurrent, sandbox, recentUnchecked,
				otherBaseline)
			.doesNotContain(oldCurrent, oldUnchecked);
	}

	@Test
	void zeroDaysKeepsCheckHistory() {
		long query = query("kept");
		long baseline = measurement(query, "BASELINE", 1000);
		check(query, baseline, measurement(query, "CURRENT", 1000), 1000);
		check(query, baseline, measurement(query, "CURRENT", 1000), 1000);
		audit("old", 1000);

		cleanup(0, 30).run();

		assertThat(ids("check_result")).hasSize(2);
		assertThat(ids("measurement")).hasSize(3);
		assertThat(ids("audit_log")).isEmpty();
	}

	@Test
	void auditLogFollowsItsOwnRetention() {
		audit("expired", 31);
		audit("kept", 29);

		cleanup(1, 0).run();
		assertThat(ids("audit_log")).hasSize(2);

		cleanup(1, 30).run();
		assertThat(jdbc.sql("SELECT username FROM audit_log").query(String.class).list()).containsExactly("kept");
	}

	private static HistoryCleanup cleanup(int retentionDays, int auditRetentionDays) {
		return new HistoryCleanup(jdbc, new QsProperties(null, null, null, null, null, null,
				new QsProperties.Schedule("-", "", "", retentionDays, auditRetentionDays), null, null));
	}

	private static long query(String name) {
		jdbc.sql("INSERT INTO monitored_query (team_id, name, sql_text, params, executable_sql, active, created_at) "
				+ "VALUES (1, ?, 'SELECT 1', '[]', 'SELECT 1', 1, NOW())").param(name).update();
		return lastId("monitored_query");
	}

	private static long measurement(long query, String kind, int daysAgo) {
		jdbc.sql("INSERT INTO measurement (query_id, kind, exec_time_ms, rows_examined, rows_returned, plan, indexes, "
				+ "sample_count, measured_at, variant) VALUES (?, ?, 1, 1, 1, '[]', '[]', 5, ?, 0)")
			.params(query, kind, LocalDateTime.now().minusDays(daysAgo))
			.update();
		return lastId("measurement");
	}

	private static long check(long query, long baseline, Long current, int daysAgo) {
		jdbc.sql("INSERT INTO check_result (query_id, baseline_id, current_id, status, reasons, plan_changed, checked_at, variant) "
				+ "VALUES (?, ?, ?, 'OK', '[]', 0, ?, 0)")
			.params(query, baseline, current, LocalDateTime.now().minusDays(daysAgo))
			.update();
		return lastId("check_result");
	}

	private static void audit(String username, int daysAgo) {
		jdbc.sql("INSERT INTO audit_log (at, username, action, status, ip) VALUES (?, ?, 'x', 200, '::1')")
			.params(LocalDateTime.now().minusDays(daysAgo), username)
			.update();
	}

	private static long lastId(String table) {
		return jdbc.sql("SELECT MAX(id) FROM " + table).query(Long.class).single();
	}

	private static List<Long> ids(String table) {
		return jdbc.sql("SELECT id FROM " + table + " ORDER BY id").query(Long.class).list();
	}

}
