package com.querysentinel.diagnose;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.measure.TableInfo;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ProjectScanTests {

	private static final SourceFile ORDER = new SourceFile("src/Order.java", """
			package shop;
			import jakarta.persistence.*;
			// @Entity class Fake { }
			@Entity
			@Table(name = "orders", indexes = { @Index(name = "idx_status", columnList = "status, createdAt DESC") })
			@Getter
			public class Order extends BaseTime {
				@Id @GeneratedValue(strategy = GenerationType.IDENTITY)
				private Long id;
				@ManyToOne(fetch = FetchType.LAZY)
				@JoinColumn(name = "user_id")
				private User user;
				@Enumerated(EnumType.STRING)
				private OrderStatus status = OrderStatus.PENDING;
				@OneToMany(mappedBy = "order")
				private List<OrderItem> items = new ArrayList<>();
				@Lob
				private String memo;
				@Embedded
				private Address address;
				@Transient
				private int cached;
				private static final int MAX = 3;
				public boolean isPending() { return status == OrderStatus.PENDING; }
			}
			""");

	private static final SourceFile OTHERS = new SourceFile("src/Others.java", """
			import jakarta.persistence.*;
			@MappedSuperclass abstract class BaseTime { @Column(updatable = false) private LocalDateTime createdAt; }
			@Embeddable class Address { private String city; private String zipCode; }
			@Entity @Table(name = "users") class User { @Id Long id; @Column(unique = true) String email; }
			@Entity class OrderItem { @Id Long id; @ManyToOne Order order; int quantity; }
			""");

	private static List<String> queries(SourceFile... more) {
		return scan(more).found().stream().map(FoundQuery::sql).toList();
	}

	private static ProjectQueries scan(SourceFile... more) {
		List<SourceFile> files = java.util.stream.Stream.concat(java.util.stream.Stream.of(ORDER, OTHERS), java.util.Arrays.stream(more))
			.toList();
		return new ProjectQueries(files, new JpaModel(files));
	}

	@Test
	void entitiesBecomeTables() {
		Map<String, TableInfo> tables = new JpaModel(List.of(ORDER, OTHERS)).tables();
		assertThat(tables).containsOnlyKeys("orders", "users", "order_item");
		assertThat(tables.get("orders").columns()).containsOnlyKeys("created_at", "id", "user_id", "status", "memo", "city", "zip_code")
			.containsEntry("memo", "longtext")
			.containsEntry("created_at", "datetime");
		assertThat(tables.get("orders").indexes()).extracting(index -> index.name() + index.columns())
			.containsExactlyInAnyOrder("PRIMARY[id]", "fk_user_id[user_id]", "idx_status[status, created_at DESC]");
		assertThat(tables.get("users").indexes()).extracting("name").containsExactlyInAnyOrder("PRIMARY", "uk_email");
	}

	@Test
	void kotlinEntitiesAreReadFromTheConstructor() {
		SourceFile kotlin = new SourceFile("User.kt", """
				import jakarta.persistence.*
				@Entity
				@Table(name = "members")
				class Member(
				    @Column(nullable = false, unique = true)
				    val email: String,
				    var nickName: String? = null,
				    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
				    val id: Long = 0L,
				) {
				    var visits: Int = 0
				    fun visit() { visits++ }
				}
				interface MemberRepository : JpaRepository<Member, Long> {
				    fun findByNickNameOrderByVisitsDesc(nickName: String): List<Member>
				}
				""");
		JpaModel model = new JpaModel(List.of(kotlin));
		assertThat(model.tables().get("members").columns()).containsOnlyKeys("email", "nick_name", "id", "visits");
		assertThat(new ProjectQueries(List.of(kotlin), model).found()).extracting(FoundQuery::sql)
			.containsExactly("SELECT * FROM members WHERE nick_name = ? ORDER BY visits DESC");
	}

	@Test
	void repositoryMethodsBecomeSql() {
		assertThat(queries(new SourceFile("OrderRepository.java", """
				public interface OrderRepository extends JpaRepository<Order, Long>, OrderCustom {
					List<Order> findTop10ByStatusAndCreatedAtAfterOrderByCreatedAtDesc(OrderStatus status, LocalDateTime from);
					Page<Order> findByUserId(Long userId, Pageable pageable);
					List<Order> findByUserEmailContaining(String email);
					boolean existsByAddressCityOrMemoIsNull(String city);
					long countByStatusIn(List<OrderStatus> statuses);
					@Query("select o from Order o where o.memo = :memo")
					List<Order> findByMemo(String memo);
					Optional<Order> findByNothingLikeThis(String x);
				}
				"""))).containsExactlyInAnyOrder(
				"SELECT * FROM orders WHERE status = ? AND created_at > ? ORDER BY created_at DESC LIMIT 10",
				"SELECT * FROM orders WHERE user_id = ? LIMIT ? OFFSET ?",
				"SELECT t.* FROM orders t JOIN users user ON t.user_id = user.id WHERE user.email LIKE '%?%'",
				"SELECT 1 FROM orders WHERE city = ? OR memo IS NULL LIMIT 1",
				"SELECT COUNT(*) FROM orders WHERE status IN (?)", "select o.* from orders o where o.memo = ?");
	}

	@Test
	void jpqlIsConvertedOnlyWhenItsMeaningIsCertain() {
		ProjectQueries scanned = scan(new SourceFile("R.java", """
				interface R extends JpaRepository<Order, Long> {
					@Query("SELECT new shop.Dto(o.id, u.email) FROM Order o JOIN o.user u LEFT JOIN FETCH o.items i WHERE o.createdAt > :from AND o.status = shop.OrderStatus.PENDING")
					List<Dto> a(LocalDateTime from);
					@Query(value = \"""
							SELECT count(o) FROM Order o
							WHERE o.user.email = ?1 AND o.user.id = ?2\""")
					long b(String email, long id);
					@Query(value = "SELECT * FROM orders WHERE DATE(created_at) = :day", nativeQuery = true)
					List<Order> c(LocalDate day);
					@Query("SELECT o FROM Order o WHERE o.items IS EMPTY")
					List<Order> d();
				}
				"""));
		assertThat(scanned.found()).extracting(FoundQuery::sql)
			.containsExactlyInAnyOrder("SELECT o.id, u.email FROM orders o JOIN users u ON o.user_id = u.id "
					+ "LEFT JOIN order_item i ON i.order_id = o.id WHERE o.created_at > ? AND o.status = 'PENDING'",
					"SELECT count(o.id) FROM orders o JOIN users o_user ON o.user_id = o_user.id WHERE o_user.email = ? AND o.user_id = ?",
					"SELECT * FROM orders WHERE DATE(created_at) = ?");
		assertThat(scanned.unsupported()).isEqualTo(1);
	}

	@Test
	void entitiesJoinedByCommaAndFullyQualifiedAnnotationsAreConverted() {
		assertThat(queries(new SourceFile("R.java", """
				interface R extends JpaRepository<Order, Long> {
					@org.springframework.data.jpa.repository.Query("select o from OrderItem i, Order o where o.id = i.order.id and o.user.email = :a")
					List<Order> findByEmail(String a);
					@Query("select u from User u where exists (select 1 from Order o where o.user = u and o.status = :s)")
					List<User> buyers(String s);
				}
				"""))).containsExactlyInAnyOrder(
				"select o.* from order_item i CROSS JOIN orders o JOIN users o_user ON o.user_id = o_user.id where o.id = i.order_id and o_user.email = ?",
				"select u.* from users u where exists (select 1 from orders o where o.user_id = u.id and o.status = ?)");
	}

	@Test
	void sqlStringsAreFoundInEveryLanguage() {
		assertThat(queries(new SourceFile("Dao.java", """
				class Dao {
					// jdbc.query("SELECT 1 FROM commented_out");
					char quote = '"';
					String a = "SELECT id FROM orders " + /* 상태 */ "WHERE status = '" + status + "' AND user_id = " + id;
					String label = "Select an order from the list";
				}
				"""), new SourceFile("repo.py", """
				# "SELECT 1 FROM commented_out"
				cur.execute("SELECT id FROM users WHERE email = %s AND name = '%s'" % (a, b))
				cur.execute(f'''
				    SELECT * FROM orders
				    WHERE user_id = {user.id}
				''')
				"""), new SourceFile("repo.ts", """
				const rows = await db.query(`SELECT * FROM orders WHERE id IN ${ids} AND status = $1`, [s]);
				const it = 'don\\'t';
				"""), new SourceFile("repo.php", """
				<?php $rows = $pdo->query('SELECT * FROM users WHERE id = ' . $id . ' LIMIT 1');
				"""))).containsExactlyInAnyOrder("SELECT id FROM orders WHERE status = ? AND user_id = ?",
				"SELECT id FROM users WHERE email = ? AND name = ?", "SELECT * FROM orders WHERE user_id = ?",
				"SELECT * FROM orders WHERE id IN (?) AND status = ?", "SELECT * FROM users WHERE id = ? LIMIT 1");
	}

	@Test
	void partsThatDoNotAffectTheReviewAreDropped() {
		assertThat(queries(new SourceFile("a.sql", """
				SELECT id -- 번호
				FROM shop.orders o JOIN shop.users u ON u.id = o.user_id WHERE o.id = 1 /* 잠금 */ FOR UPDATE SKIP LOCKED;
				SELECT TABLE_NAME FROM information_schema.TABLES;
				"""))).containsExactly("SELECT id FROM orders o JOIN users u ON u.id = o.user_id WHERE o.id = 1");
	}

	/** 뒤에 WHERE를 덧붙이는 문자열을 "조건 없이 전체를 읽는다"고 하면 틀린 지적이다. */
	@Test
	void sqlBuiltPieceByPieceIsNotJudged() {
		ProjectQueries scanned = scan(new SourceFile("Dao.java", """
				class Dao { void a() {
					String sql = "SELECT * FROM orders ";
					if (x) sql += "WHERE id = 1";
					StringBuilder sb = new StringBuilder();
					sb.append("SELECT * FROM users ");
				} }
				"""));
		assertThat(scanned.found()).isEmpty();
		assertThat(scanned.unsupported()).isEqualTo(2);
	}

	@Test
	void myBatisMappersKeepTheirLines() {
		List<FoundQuery> found = scan(new SourceFile("OrderMapper.xml", """
				<?xml version="1.0" encoding="UTF-8"?>
				<!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
				<mapper namespace="shop.OrderMapper">
				  <sql id="columns">id, status</sql>
				  <select id="search" resultType="Order">
				    SELECT <include refid="columns"/> FROM orders
				    <where>
				      <if test="status != null">AND status = #{status}</if>
				      <if test="ids != null">AND id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach></if>
				      <choose><when test="a">AND user_id <![CDATA[<]]> #{a}</when><otherwise>AND 1 = 1</otherwise></choose>
				    </where>
				    ORDER BY ${sort}
				  </select>
				  <update id="u">UPDATE orders SET status = 1</update>
				</mapper>
				""")).found();
		assertThat(found).singleElement().satisfies(query -> {
			assertThat(query.sql()).isEqualTo("SELECT id, status FROM orders WHERE status = ? AND id IN (?) AND user_id < ? ORDER BY ?");
			assertThat(query.line()).isEqualTo(5);
		});
	}

	@Test
	void mapperXmlNeverReadsOutsideFiles() {
		assertThat(scan(new SourceFile("Evil.xml", """
				<!DOCTYPE mapper [<!ENTITY x SYSTEM "file:///etc/passwd">]>
				<mapper namespace="a"><select id="b">SELECT &x; FROM orders</select></mapper>
				""")).found()).isEmpty();
	}

	@Test
	void migrationsAreAppliedInOrder() {
		SchemaScript script = new SchemaScript(com.querysentinel.common.Engine.MYSQL);
		SqlScript.split("""
				-- 주문; 테이블
				CREATE TABLE IF NOT EXISTS `shop`.`Orders` (
				  id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
				  user_id BIGINT NOT NULL COMMENT 'a, (b); c',
				  status VARCHAR(20) NOT NULL, price DECIMAL(10, 2), email VARCHAR(100) UNIQUE,
				  PRIMARY KEY (id), KEY `idx_old` (`status`), UNIQUE KEY uk (user_id, status),
				  FULLTEXT KEY ft (email), CONSTRAINT fk_u FOREIGN KEY (user_id) REFERENCES users (id)
				) ENGINE=InnoDB;
				ALTER TABLE orders ADD COLUMN memo TEXT NULL, ADD INDEX idx_memo (memo(20) , price DESC), DROP INDEX idx_old, DROP COLUMN email;
				CREATE UNIQUE INDEX idx_price ON orders (price);
				CREATE TABLE gone (id INT PRIMARY KEY); DROP TABLE gone;
				""").forEach(statement -> script.apply(statement.sql()));
		assertThat(script.tables()).containsOnlyKeys("orders");
		TableInfo orders = script.tables().get("orders");
		assertThat(orders.columns()).containsOnlyKeys("id", "user_id", "status", "price", "memo").containsEntry("memo", "text");
		assertThat(orders.indexes()).extracting(index -> index.name() + index.unique() + index.columns())
			.containsExactlyInAnyOrder("PRIMARYtrue[id]", "uktrue[user_id, status]", "idx_memofalse[memo(20), price DESC]",
					"idx_pricetrue[price]");
	}

	@Test
	void postgresMigrationsAreRead() {
		SchemaScript script = new SchemaScript(com.querysentinel.common.Engine.POSTGRES);
		SqlScript.split("""
				CREATE EXTENSION IF NOT EXISTS vector;
				CREATE TABLE IF NOT EXISTS public.orders (
				  id BIGSERIAL PRIMARY KEY, user_id BIGINT NOT NULL REFERENCES users (id), code VARCHAR(20),
				  status TEXT NOT NULL, tags TEXT[], meta JSONB, created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT now(),
				  CONSTRAINT uk_code UNIQUE (code)
				);
				CREATE FUNCTION f() RETURNS trigger AS $body$ BEGIN DROP TABLE orders; RETURN NEW; END; $body$ LANGUAGE plpgsql;
				CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_user ON ONLY orders USING btree (user_id, created_at DESC);
				CREATE INDEX idx_wait ON orders (status) WHERE status = 'WAIT';
				CREATE INDEX idx_meta ON orders USING gin (meta);
				CREATE INDEX idx_lower ON orders (lower(status));
				CREATE INDEX idx_gone ON orders (code); DROP INDEX IF EXISTS idx_gone;
				ALTER TABLE ONLY orders DROP CONSTRAINT IF EXISTS uk_code;
				ALTER TABLE IF EXISTS orders RENAME COLUMN code TO order_code;
				ALTER TABLE orders RENAME TO purchases;
				""").forEach(statement -> script.apply(statement.sql()));
		assertThat(script.tables()).containsOnlyKeys("purchases");
		TableInfo table = script.tables().get("purchases");
		assertThat(table.clustered()).isFalse();
		assertThat(table.columns()).containsOnlyKeys("id", "user_id", "order_code", "status", "tags", "meta", "created_at")
			.containsEntry("status", "varchar")
			.containsEntry("tags", "json");
		assertThat(table.indexes()).extracting(index -> index.name() + index.unique() + index.columns() + index.isPartial())
			.containsExactlyInAnyOrder("PRIMARYtrue[id]false", "idx_userfalse[user_id, created_at DESC]false",
					"idx_waitfalse[status]true", "idx_lowerfalse[(lower(status))]false");
	}

	@Test
	void queriesInsideLoopsAreReported() {
		assertThat(LoopCallScanner.scan(List.of(new SourceFile("S.java", """
				class S { void a() {
					for (Order order : orderRepository.findAll()) {
						User user = userRepository.findById(order.getUserId()).orElseThrow();
						String json = objectMapper.getName();
					}
					ids.forEach(id -> { userDao.selectOne(id); });
					userRepository.findById(1L);
				} }
				""")))).extracting(FoundQuery::line).containsExactly(3, 6);
	}

	@Test
	void digestsBecomeReadableSql() {
		assertThat(DigestReader.normalize(
				"SELECT `o` . `id` , COUNT ( * ) FROM `shop` . `orders` `o` WHERE `o` . `status` IN (...) AND DATE ( `o` . `created_at` ) = ? LIMIT ?",
				"shop")).isEqualTo("SELECT `o`.`id`, COUNT(*) FROM `orders` `o` WHERE `o`.`status` IN (?) AND DATE(`o`.`created_at`) = ? LIMIT ?");
	}

}
