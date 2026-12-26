package com.querysentinel.diagnose;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.Engine;
import com.querysentinel.measure.TableInfo;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** 올린 파일에서 나온 SQL이 지나치게 깊거나 크고, 소스가 중간에 잘려 있어도 진단 전체가 실패하지 않는지 본다. */
class HostileUploadTests {

	static Stream<Arguments> statements() {
		return Stream.of(
				statement("깊은 괄호", "SELECT a FROM t WHERE " + "(".repeat(3_000) + "a = 1" + ")".repeat(3_000)),
				statement("닫지 않은 괄호", "SELECT a FROM t WHERE " + "(".repeat(3_000) + "a = 1"),
				statement("긴 OR", "SELECT a FROM t WHERE " + "a = 1 OR ".repeat(20_000) + "a = 2"),
				statement("긴 AND", "SELECT a FROM t WHERE " + "a = 1 AND ".repeat(20_000) + "a = 2"),
				statement("긴 IN 목록", "SELECT a FROM t WHERE a IN (" + "1,".repeat(200_000) + "1)"),
				statement("깊은 서브쿼리", "SELECT a FROM t WHERE a IN (".repeat(300) + "SELECT a FROM t" + ")".repeat(300)),
				statement("깊은 함수", "SELECT " + "abs(".repeat(2_000) + "a" + ")".repeat(2_000) + " FROM t"),
				statement("긴 UNION", "SELECT a FROM t" + " UNION SELECT a FROM t".repeat(5_000)),
				statement("많은 조인", "SELECT t.a FROM t" + IntStream.range(0, 3_000).mapToObj(i -> " JOIN t j" + i + " ON j" + i + ".a = t.a")
					.collect(Collectors.joining())),
				statement("긴 연산", "SELECT a FROM t WHERE a = " + "1+".repeat(50_000) + "1"));
	}

	private static Arguments statement(String name, String sql) {
		return Arguments.of(name, sql);
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("statements")
	void reviewsAHostileStatementWithoutFailing(String name, String sql) {
		FindingCollector collector = new FindingCollector(Map.of(), Engine.MYSQL);

		assertTimeoutPreemptively(Duration.ofSeconds(20), () -> assertThatCode(() -> {
			FoundQuery query = new FoundQuery(sql, "a.sql", 1, false, null);
			FindingCollector.tables(List.of(query), Engine.MYSQL);
			collector.review(query);
			collector.findings();
		}).doesNotThrowAnyException());
	}

	/** 잘린 파일은 흔하다. 어느 위치에서 잘려도 분석은 끝나야 한다. */
	@Test
	void survivesSourcesCutAtAnyPosition() {
		List<SourceFile> samples = List.of(new SourceFile("A.java", """
				import jakarta.persistence.Entity;
				@Entity @Table(name = "orders", indexes = @Index(columnList = "state, id desc"))
				class Order { @Id Long id; @Column(name = "state") String state; @ManyToOne @JoinColumn(name = "user_id") User user; }
				interface OrderRepository extends JpaRepository<Order, Long> {
					@Query("select o from Order o where o.user.id = :id")
					List<Order> mine(Long id);
					List<Order> findTop3ByStateOrderByIdDesc(String state);
					default List<Order> open() { return findTop3ByStateOrderByIdDesc("x"); }
					String Q = \"""
							SELECT * FROM orders WHERE state IN (:s) -- c
							\""" + " AND id > " + last;
					void loop() { for (Long id : ids) { orderRepository.findById(id); } ids.forEach(i -> orderRepository.count(i)); }
				}
				"""), new SourceFile("a.sql", """
				CREATE TABLE `orders` (id bigint NOT NULL, state varchar(10), PRIMARY KEY (id), KEY k (state(3) desc), FOREIGN KEY (id) REFERENCES u (id));
				CREATE INDEX i ON orders (state);
				ALTER TABLE orders ADD COLUMN (a int), DROP INDEX k, RENAME COLUMN state TO status;
				DROP INDEX i ON orders;
				CREATE FUNCTION f() RETURNS int AS $body$ SELECT 1; $body$;
				SELECT * FROM orders WHERE state = '#{x}' /* c */;
				"""), new SourceFile("a.xml", """
				<!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "x.dtd">
				<mapper namespace="m"><sql id="c">a, b</sql><select id="q">SELECT <include refid="c"/> FROM orders
				<where><if test="x">AND a = #{a}</if><foreach collection="l" item="i" open="(" close=")" separator=",">#{i}</foreach></where></select></mapper>
				"""));
		List<String> failures = new ArrayList<>();

		assertTimeoutPreemptively(Duration.ofSeconds(60), () -> {
			for (SourceFile sample : samples) {
				for (int length = 0; length <= sample.text().length(); length++) {
					SourceFile cut = new SourceFile(sample.path(), sample.text().substring(0, length));
					for (SourceFile file : List.of(cut, new SourceFile(sample.path(), sample.text().substring(length)))) {
						try {
							analyze(file);
						}
						catch (ApiException expected) {
							// 읽을 수 없다고 알려 주는 것은 괜찮다
						}
						catch (RuntimeException | StackOverflowError e) {
							failures.add(sample.path() + " " + length + ": " + e + " at " + e.getStackTrace()[0]);
						}
					}
				}
			}
		});

		org.assertj.core.api.Assertions.assertThat(failures).isEmpty();
	}

	private static void analyze(SourceFile file) {
		List<SourceFile> files = List.of(file);
		JpaModel model = new JpaModel(files);
		ProjectQueries queries = new ProjectQueries(files, model);
		Map<String, TableInfo> tables = model.tables();
		for (Engine engine : Engine.values()) {
			SchemaScript schema = new SchemaScript(engine);
			if (file.hasExtension("sql")) {
				SqlScript.split(file.text()).forEach(statement -> schema.apply(statement.sql()));
			}
			FindingCollector collector = new FindingCollector(file.hasExtension("sql") ? schema.tables() : tables, engine);
			queries.found().forEach(collector::review);
			collector.findings();
		}
		LoopCallScanner.scan(files);
	}

}
