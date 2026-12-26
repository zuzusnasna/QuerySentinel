package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.measure.SchemaReader;
import com.querysentinel.schema.IndexAnalyzer;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/** 실제 MySQL과 PostgreSQL에 쿼리를 실행해 만든 통계로 미사용·통합 가능 인덱스를 찾는지 확인한다. */
class IndexAnalyzerTests {

	@Test
	void mysqlStatisticsDecideUnusedAndMergeableIndexes() throws Exception {
		MySqlContainers.rootSql("""
				CREATE DATABASE usage_t; USE usage_t;
				CREATE TABLE parents (id INT PRIMARY KEY);
				CREATE TABLE t (id INT PRIMARY KEY, a INT, b INT, c INT, d INT, e INT, parent_id INT,
				  UNIQUE KEY uq_c (c), KEY idx_used (a), KEY idx_unused (b), KEY idx_de (d, e), KEY idx_dc (d, c),
				  KEY idx_parent (parent_id), FOREIGN KEY (parent_id) REFERENCES parents (id));
				INSERT INTO t (id, a, b, c, d, e) VALUES (1,1,1,1,1,1), (2,2,2,2,2,2);
				GRANT SELECT ON usage_t.* TO 'qs_target'@'%';
				GRANT SELECT ON usage_t.* TO 'qs_sandbox'@'%';""");

		assertThat(analyzeMySql("qs_target", "target'pw").unavailable()).contains("기록된 조회가 없");

		MySqlContainers.rootSql("""
				USE usage_t;
				SELECT * FROM t FORCE INDEX (idx_used) WHERE a = 1;
				SELECT * FROM t FORCE INDEX (idx_dc) WHERE d = 1;
				SELECT * FROM t FORCE INDEX (idx_de) WHERE d = 1;
				SELECT * FROM t FORCE INDEX (idx_de) WHERE d = 2;""");

		IndexAnalyzer.Analysis found = analyzeMySql("qs_target", "target'pw");
		assertThat(found.unavailable()).isNull();
		assertThat(found.recent()).isTrue();
		// 유니크, 기본 키, 외래 키를 받치는 인덱스는 쓰인 기록이 없어도 권하지 않는다
		assertThat(found.unused()).extracting(IndexAnalyzer.Unused::name).containsExactly("idx_unused");
		assertThat(found.merges()).singleElement().satisfies(merge -> {
			assertThat(merge.first().name()).isEqualTo("idx_de");
			assertThat(merge.second().name()).isEqualTo("idx_dc");
			assertThat(merge.columns()).containsExactly("d", "e", "c");
		});

		// qs_sandbox에는 통계 테이블 권한이 없다
		IndexAnalyzer.Analysis denied = analyzeMySql("qs_sandbox", "sandbox");
		assertThat(denied.unavailable()).contains("GRANT SELECT ON performance_schema.table_io_waits_summary_by_index_usage");
		assertThat(denied.unused()).isEmpty();
	}

	@Test
	void postgresStatisticsDecideUnusedAndMergeableIndexes() throws Exception {
		try (var postgres = new GenericContainer<>("postgres:17.6").withExposedPorts(5432)
			.withEnv("POSTGRES_PASSWORD", "root")
			.waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*", 2))) {
			postgres.start();
			psql(postgres, """
					CREATE TABLE t (id int PRIMARY KEY, a int, b int, c int, d int, e int, name text);
					CREATE INDEX idx_used ON t (a);
					CREATE INDEX idx_unused ON t (b);
					CREATE UNIQUE INDEX uq_partial ON t (c) WHERE c > 0;
					CREATE INDEX idx_de ON t (d, e);
					CREATE INDEX idx_dc ON t (d, c);
					CREATE INDEX idx_name ON t (d, name text_pattern_ops);
					INSERT INTO t SELECT i, i, i, i, i, i, i::text FROM generate_series(1, 1000) i;""");
			psql(postgres, "SELECT pg_stat_reset()");
			psql(postgres, """
					SET enable_seqscan = off; SET enable_bitmapscan = off;
					SELECT * FROM t WHERE a = 1;
					SELECT * FROM t WHERE d = 1 AND e = 1;
					SELECT * FROM t WHERE d = 2 AND e = 2;
					SELECT * FROM t WHERE d = 1 AND c = 1;""");
			Thread.sleep(1500);

			String url = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(5432) + "/postgres";
			try (Connection connection = DriverManager.getConnection(url, "postgres", "root")) {
				IndexAnalyzer.Analysis found = analyze(connection, "public", List.of("t"));
				assertThat(found.unavailable()).isNull();
				assertThat(found.since()).isNotNull();
				assertThat(found.recent()).isTrue();
				assertThat(found.unused()).extracting(IndexAnalyzer.Unused::name).contains("idx_unused")
					.doesNotContain("PRIMARY", "uq_partial", "idx_used");
				// 연산자 클래스가 다른 idx_name은 합치면 잃으므로 후보가 아니다
				assertThat(found.merges()).allSatisfy(merge -> assertThat(List.of(merge.first().name(), merge.second().name()))
					.containsExactlyInAnyOrder("idx_de", "idx_dc")).hasSize(1);
				connection.createStatement().execute("SET track_counts = off");
				assertThat(analyze(connection, "public", List.of("t")).unavailable()).contains("track_counts");
			}
		}
	}

	private static IndexAnalyzer.Analysis analyzeMySql(String user, String password) throws Exception {
		String url = "jdbc:mysql://" + MySqlContainers.sandboxHost() + ":" + MySqlContainers.sandboxPort() + "/usage_t";
		try (Connection connection = DriverManager.getConnection(url, user, password)) {
			return analyze(connection, "usage_t", List.of("t", "parents"));
		}
	}

	private static IndexAnalyzer.Analysis analyze(Connection connection, String schema, List<String> tables) throws Exception {
		return IndexAnalyzer.analyze(connection, schema, new SchemaReader().read(connection, schema, tables).values());
	}

	private static void psql(GenericContainer<?> postgres, String sql) throws Exception {
		var result = postgres.execInContainer("psql", "-U", "postgres", "-v", "ON_ERROR_STOP=1", "-Atc", sql);
		if (result.getExitCode() != 0) {
			throw new IllegalStateException(result.getStderr());
		}
	}

}
