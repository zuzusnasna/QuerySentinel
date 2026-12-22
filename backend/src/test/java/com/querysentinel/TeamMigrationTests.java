package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 팀이 없던 때의 데이터가 업그레이드한 뒤에도 그대로 보이는지 확인한다. */
class TeamMigrationTests {

	@Test
	void existingDataMovesToTheDefaultTeam() {
		DataSourceProperties tool = MySqlContainers.tool();
		DriverManagerDataSource root = new DriverManagerDataSource(tool.getUrl(), "root", tool.getPassword());
		JdbcClient.create(root).sql("CREATE DATABASE before_teams").update();
		DriverManagerDataSource old = new DriverManagerDataSource(
				tool.getUrl().replace("/querysentinel", "/before_teams"), "root", tool.getPassword());
		Flyway.configure().dataSource(old).target("5").load().migrate();
		JdbcClient jdbc = JdbcClient.create(old);
		jdbc.sql("""
				INSERT INTO account (username, password_hash, role, active, must_change_password, session_version, created_at)
				VALUES ('admin', 'x', 'ADMIN', 1, 0, 3, NOW()), ('kim', 'x', 'EDITOR', 1, 0, 0, NOW())""").update();
		jdbc.sql("INSERT INTO monitored_query (name, sql_text, params, executable_sql, active, created_at) VALUES ('q', '', '[]', '', 1, NOW())")
			.update();
		jdbc.sql("INSERT INTO experiment (kind, status, notes, created_at) VALUES ('GROWTH', 'DONE', '[]', NOW())").update();
		jdbc.sql("""
				INSERT INTO audit_log (at, username, action, status, ip)
				VALUES (NOW(), 'kim', 'a', 200, ''), (NOW(), '(없는 계정)', 'a', 401, ''), (NOW(), '(SSO)', 'a', 401, '')""")
			.update();
		jdbc.sql("UPDATE schedule_state SET value = '1' WHERE name = 'slow'").update();

		Flyway.configure().dataSource(old).load().migrate();

		assertThat(jdbc.sql("SELECT CONCAT(username, ' ', role, ' ', team_id, ' ', session_version) FROM account ORDER BY id")
			.query(String.class)
			.list()).containsExactly("admin OPERATOR 1 4", "kim EDITOR 1 0");
		assertThat(jdbc.sql("SELECT team_id FROM monitored_query UNION ALL SELECT team_id FROM experiment")
			.query(Long.class)
			.list()).containsExactly(1L, 1L);
		assertThat(jdbc.sql("SELECT CONCAT(username, ' ', COALESCE(team_id, '-')) FROM audit_log ORDER BY id")
			.query(String.class)
			.list()).containsExactly("kim 1", "(없는 계정) -", "(SSO) -");
		assertThat(jdbc.sql("SELECT value FROM schedule_state WHERE name = 'slow:1'").query(String.class).single())
			.isEqualTo("1");
	}

}
