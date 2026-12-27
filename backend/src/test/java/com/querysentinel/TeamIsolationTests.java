package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.querysentinel.account.AccountService;
import com.querysentinel.account.LoginUser;
import com.querysentinel.team.TeamId;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 서로 다른 DB를 연결한 두 팀이 상대의 데이터를 볼 수도 바꿀 수도 없는지 확인한다. */
@SpringBootTest
@AutoConfigureMockMvc
@TestInstance(Lifecycle.PER_CLASS)
class TeamIsolationTests {

	private static final String PASSWORD = "temporary-pw-1";

	/** 로그인한 사람의 팀과 상관없는 주소. 새 주소를 여기에 넣기 전에 정말 팀 데이터가 없는지 확인한다 */
	private static final Set<String> NOT_TEAM_DATA = Set.of("GET /api/llm", "PUT /api/llm", "GET /api/sso", "POST /api/account/password", "GET /api/teams",
			"POST /api/teams");

	@DynamicPropertySource
	static void databases(DynamicPropertyRegistry registry) {
		MySqlContainers.register(registry);
	}

	@Autowired
	MockMvc mvc;

	@Autowired
	JsonMapper json;

	@Autowired
	AccountService accounts;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	@Qualifier("requestMappingHandlerMapping")
	RequestMappingHandlerMapping mappings;

	private long shopTeam;

	/** 기본 팀이 가진 것들. 주소의 첫 단어 → 번호 */
	private final Map<String, Long> defaultTeamIds = new HashMap<>();

	@BeforeAll
	void twoTeams() throws Exception {
		MySqlContainers.rootSql("""
				CREATE DATABASE shop; CREATE TABLE shop.items (id INT PRIMARY KEY AUTO_INCREMENT, kind INT NOT NULL, note CHAR(100) NOT NULL);
				INSERT INTO shop.items (kind, note) WITH RECURSIVE n AS (SELECT 1 i UNION ALL SELECT i + 1 FROM n WHERE i < 1000) SELECT i, 'x' FROM n;
				INSERT INTO shop.items (kind, note) SELECT a.id + b.id, 'y' FROM shop.items a JOIN shop.items b ON b.id <= 30;
				ANALYZE TABLE shop.items;
				CREATE USER shop_read IDENTIFIED BY 'shop-read-pw'; CREATE USER shop_box IDENTIFIED BY 'shop-box-pw';
				GRANT SELECT ON shop.* TO shop_read; GRANT SELECT ON shop.* TO shop_box; GRANT ALL ON \\`sandbox\\_%\\`.* TO shop_box;
				GRANT SELECT ON performance_schema.events_statements_history TO shop_read;
				GRANT SELECT ON performance_schema.events_statements_history TO shop_box;"""
			.replace("\\`", "`"));
		shopTeam = send("admin", "POST", "/api/teams", Map.of("name", "쇼핑"), 201).get("id").asLong();
		send("admin", "POST", "/api/users",
				Map.of("username", "shop-admin", "password", PASSWORD, "role", "ADMIN", "teamId", shopTeam), 201);
		jdbc.sql("UPDATE account SET must_change_password = 0 WHERE username = 'shop-admin'").update();

		assertThat(send("shop-admin", "GET", "/api/health/dependencies", null, 200).toString())
			.isEqualTo("{\"tool\":\"UP\",\"target\":\"NOT_SET\",\"sandbox\":\"NOT_SET\"}");
		send("shop-admin", "POST", "/api/queries", query("early", "SELECT id FROM items WHERE kind = 7"), 409);
		send("admin", "PUT", "/api/teams/" + shopTeam + "/connection", connection("shop-read-pw"), 200);
		// 연결한 뒤 첫 요청부터 이 팀의 스키마를 쓴다
		long first = send("shop-admin", "POST", "/api/queries", query("first", "SELECT id FROM items WHERE kind = 7"), 201)
			.get("id")
			.asLong();
		call("shop-admin", "DELETE", "/api/queries/" + first, null, 204);

		long query = send("admin", "POST", "/api/queries",
				query("secret query", "SELECT id FROM orders WHERE status = 'PENDING' ORDER BY total_amount LIMIT 5"), 201)
			.get("id")
			.asLong();
		send("admin", "POST", "/api/queries/" + query + "/baseline", null, 200);
		long suggestion = send("admin", "POST", "/api/queries/" + query + "/suggestions", null, 200).get(0).get("id").asLong();
		long verification = send("admin", "POST", "/api/suggestions/" + suggestion + "/verify", null, 202).get("id").asLong();
		long experiment = send("admin", "POST", "/api/experiments/growth", Map.of("factor", 2), 202).get("id").asLong();
		long account = send("admin", "GET", "/api/users?search=admin", null, 200).get(0).get("id").asLong();
		long diagnosis = send("admin", "POST", "/api/diagnoses/database", null, 200).get("id").asLong();
		long token = send("admin", "POST", "/api/tokens", Map.of("name", "ci"), 201).get("id").asLong();
		defaultTeamIds.put("tokens", token);
		defaultTeamIds.putAll(Map.of("queries", query, "suggestions", suggestion, "verifications", verification,
				"experiments", experiment, "users", account, "diagnoses", diagnosis));
		await("admin", "/api/verifications/" + verification);
		await("admin", "/api/experiments/" + experiment);
	}

	@Test
	void onlyOperatorTurnsLlm() throws Exception {
		send("shop-admin", "PUT", "/api/llm", Map.of("enabled", true), 403);
		assertThat(send("shop-admin", "GET", "/api/llm", null, 200).get("enabled").asBoolean()).isFalse();
	}

	/** 번호를 받는 모든 주소를 훑는다. 새 주소를 추가하면서 팀 확인을 빠뜨리면 여기서 실패한다. */
	@Test
	void everyIdOfAnotherTeamLooksMissing() throws Exception {
		Map<String, Object> bodies = Map.of("PUT /api/users/{id}", Map.of("role", "VIEWER", "active", false),
				"POST /api/users/{id}/password", Map.of("password", "taken-over-pw-1"), "PUT /api/queries/{id}/settings",
				Map.of("failMs", 1), "PUT /api/queries/{id}/mute", Map.of("days", 1));
		int tried = 0;
		for (String endpoint : endpoints().keySet()) {
			if (!endpoint.contains("{id}") || endpoint.contains("/api/teams/")) {
				continue;
			}
			String[] parts = endpoint.split(" ");
			String path = parts[1].replace("{id}", String.valueOf(defaultTeamIds.get(parts[1].split("/")[2])));
			send("shop-admin", parts[0], path, bodies.get(endpoint), 404);
			tried++;
		}
		assertThat(tried).isGreaterThanOrEqualTo(17);
		send("admin", "GET", "/api/queries/" + defaultTeamIds.get("queries"), null, 200);
	}

	@Test
	void everyListKnowsTheTeam() {
		Set<String> unsafe = new TreeSet<>();
		endpoints().forEach((endpoint, handler) -> {
			boolean knowsTeam = Arrays.stream(handler.getMethodParameters())
				.anyMatch(parameter -> parameter.hasParameterAnnotation(TeamId.class)
						|| parameter.getParameterType() == LoginUser.class);
			if (!knowsTeam && !NOT_TEAM_DATA.contains(endpoint) && !endpoint.contains("/api/teams/")) {
				unsafe.add(endpoint);
			}
		});
		assertThat(unsafe).isEmpty();
	}

	@Test
	void listsShowOnlyTheOwnTeam() throws Exception {
		for (String path : List.of("/api/queries", "/api/dashboard/summary", "/api/experiments?kind=GROWTH",
				"/api/schema/indexes", "/api/audit", "/api/users", "/api/users?teamId=1", "/api/dataset/export", "/api/diagnoses")) {
			String body = call("shop-admin", "GET", path, null, 200).getContentAsString();
			assertThat(body).as(path).doesNotContain("secret query", "orders", "\"admin\"", "기본 팀");
		}
		assertThat(send("shop-admin", "GET", "/api/experiments?kind=GROWTH", null, 200)).isEmpty();
		assertThat(send("shop-admin", "GET", "/api/schema/indexes", null, 200).at("/0/table").asString()).isEqualTo("items");
		assertThat(send("shop-admin", "GET", "/api/users", null, 200)).hasSize(1);
		assertThat(send("shop-admin", "GET", "/api/diagnoses", null, 200)).isEmpty();
		assertThat(call("admin", "GET", "/api/dataset/export", null, 200).getContentAsString()).contains("orders");
		assertThat(call("admin", "GET", "/api/audit", null, 200).getContentAsString()).doesNotContain("\"shop-admin\"");
	}

	@Test
	void eachTeamMeasuresAndVerifiesInItsOwnDatabase() throws Exception {
		send("shop-admin", "POST", "/api/queries", query("other", "SELECT id FROM orders LIMIT 1"), 400);
		send("shop-admin", "POST", "/api/queries", query("other", "SELECT id FROM sample.orders LIMIT 1"), 400);
		send("shop-admin", "POST", "/api/experiments/ddl", Map.of("ddl", "DROP INDEX idx_orders_user_created ON orders"), 400);

		// 다른 팀과 이름이 같아도 된다
		long id = send("shop-admin", "POST", "/api/queries", query("secret query", "SELECT id FROM items WHERE kind = 7"), 201)
			.get("id")
			.asLong();
		send("shop-admin", "POST", "/api/queries/" + id + "/baseline", null, 200);
		assertThat(send("shop-admin", "POST", "/api/checks/run", null, 200)).singleElement()
			.satisfies(check -> assertThat(check.get("queryId").asLong()).isEqualTo(id));
		JsonNode fix = send("shop-admin", "POST", "/api/queries/" + id + "/suggestions", null, 200).get(0);
		long verification = send("shop-admin", "POST", "/api/suggestions/" + fix.get("id").asLong() + "/verify", null, 202)
			.get("id")
			.asLong();
		JsonNode result = await("shop-admin", "/api/verifications/" + verification);
		assertThat(result.get("status").asString()).as(result.toString()).isEqualTo("VERIFIED");
		assertThat(MySqlContainers.rootSql("SHOW DATABASES LIKE 'sandbox%'")).isEmpty();
		call("shop-admin", "DELETE", "/api/queries/" + id, null, 204);
	}

	@Test
	void onlyOperatorsManageTeamsAndSecretsStaySecret() throws Exception {
		send("shop-admin", "GET", "/api/teams", null, 403);
		send("shop-admin", "PUT", "/api/teams/" + shopTeam + "/connection", connection("shop-read-pw"), 403);

		JsonNode wrong = send("admin", "PUT", "/api/teams/" + shopTeam + "/connection", connection("wrong"), 400);
		assertThat(wrong.get("detail").asString()).contains("Access denied").doesNotContain("shop-box-pw");
		send("admin", "PUT", "/api/teams/1/connection", connection("shop-read-pw"), 409);
		// 컨테이너가 스스로 만든 인증서는 믿을 수 없어, 완화를 고르지 않으면 거절한다
		Map<String, Object> verified = new HashMap<>(connection("shop-read-pw"));
		verified.remove("insecureTransport");
		assertThat(send("admin", "PUT", "/api/teams/" + shopTeam + "/connection", verified, 400).toString()).contains("DB에 연결할 수 없습니다");
		Map<String, Object> injected = new HashMap<>(connection("shop-read-pw"));
		injected.put("host", "db/?allowLoadLocalInfile=true&x=");
		send("admin", "PUT", "/api/teams/" + shopTeam + "/connection", injected, 400);
		send("admin", "PUT", "/api/teams/" + shopTeam + "/alert", Map.of("webhookUrl", "http://169.254.169.254/"), 400);
		send("admin", "PUT", "/api/teams/" + shopTeam + "/alert", Map.of("webhookUrl", "https://hooks.example.com/s3cret"), 200);
		send("admin", "POST", "/api/teams", Map.of("name", "쇼핑"), 409);
		send("shop-admin", "POST", "/api/teams/" + shopTeam + "/alert/test", null, 403);
		send("admin", "POST", "/api/teams/1/alert/test", null, 409);

		String teams = call("admin", "GET", "/api/teams", null, 200).getContentAsString();
		assertThat(teams).contains("\"isDefault\":true", "\"schema\":\"shop\"", "\"alertSet\":true", "\"members\":1")
			.doesNotContain("shop-read-pw", "shop-box-pw", "s3cret");
		assertThat(jdbc.sql("SELECT CONCAT_WS(' ', target_password, sandbox_password, alert_webhook) FROM team WHERE id = ?")
			.param(shopTeam)
			.query(String.class)
			.single()).doesNotContain("shop-", "s3cret");
		assertThat(jdbc.sql("SELECT GROUP_CONCAT(COALESCE(detail, '')) FROM audit_log").query(String.class).single())
			.doesNotContain("shop-read-pw", "shop-box-pw", "s3cret");
	}

	@Test
	void usersAreSearchedAndPagedByName() throws Exception {
		assertThat(send("admin", "GET", "/api/users?teamId=" + shopTeam, null, 200)).singleElement()
			.satisfies(user -> assertThat(user.get("teamName").asString()).isEqualTo("쇼핑"));
		assertThat(send("admin", "GET", "/api/users?search=SHOP-", null, 200)).hasSize(1);
		assertThat(send("admin", "GET", "/api/users?search=%25", null, 200)).isEmpty();
		assertThat(send("admin", "GET", "/api/users?after=shop-admin", null, 200)).isEmpty();
		assertThat(send("admin", "GET", "/api/users?pending=true", null, 200)).isEmpty();

		jdbc.sql("""
				INSERT INTO account (team_id, username, sso_issuer, sso_subject, role, active, must_change_password, session_version, created_at)
				VALUES (1, 'shop-newcomer', 'https://idp', 'isolation', 'VIEWER', 0, 0, 0, NOW())""").update();
		assertThat(send("admin", "GET", "/api/users?search=shop-&pending=true", null, 200)).singleElement()
			.satisfies(user -> assertThat(user.get("username").asString()).isEqualTo("shop-newcomer"));
		assertThat(send("admin", "GET", "/api/users?search=shop-&pending=false", null, 200)).singleElement()
			.satisfies(user -> assertThat(user.get("username").asString()).isEqualTo("shop-admin"));
		assertThat(send("admin", "GET", "/api/users?search=shop-", null, 200)).hasSize(2);
		jdbc.sql("DELETE FROM account WHERE username = 'shop-newcomer'").update();
	}

	/** "메서드 주소" → 처리하는 메서드 */
	private Map<String, HandlerMethod> endpoints() {
		Map<String, HandlerMethod> endpoints = new LinkedHashMap<>();
		mappings.getHandlerMethods().forEach((info, handler) -> info.getPatternValues()
			.stream()
			.filter(path -> path.startsWith("/api"))
			.forEach(path -> info.getMethodsCondition()
				.getMethods()
				.forEach(method -> endpoints.put(method + " " + path, handler))));
		assertThat(endpoints).hasSizeGreaterThan(20);
		return endpoints;
	}

	private static Map<String, Object> connection(String targetPassword) {
		return Map.of("host", MySqlContainers.sandboxHost(), "port", MySqlContainers.sandboxPort(), "schema", "shop",
				"targetUsername", "shop_read", "targetPassword", targetPassword, "sandboxUsername", "shop_box",
				"sandboxPassword", "shop-box-pw", "insecureTransport", true);
	}

	private static Map<String, Object> query(String name, String sql) {
		return Map.of("name", name, "sql", sql, "params", List.of());
	}

	private JsonNode await(String username, String path) throws Exception {
		long deadline = System.currentTimeMillis() + 60_000;
		while (System.currentTimeMillis() < deadline) {
			JsonNode job = send(username, "GET", path, null, 200);
			if (!List.of("PENDING", "RUNNING").contains(job.get("status").asString())) {
				return job;
			}
			Thread.sleep(200);
		}
		throw new AssertionError(path + " did not finish");
	}

	private JsonNode send(String username, String method, String path, Object body, int status) throws Exception {
		return json.readTree(call(username, method, path, body, status).getContentAsString());
	}

	private MockHttpServletResponse call(String username, String method, String path, Object body, int status)
			throws Exception {
		var request = MockMvcRequestBuilders.request(HttpMethod.valueOf(method), java.net.URI.create(path))
			.with(user(accounts.loadUserByUsername(username)))
			.with(csrf());
		if (body != null) {
			request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
		}
		MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
		response.setCharacterEncoding("UTF-8");
		assertThat(response.getStatus()).as(method + " " + path + " " + response.getContentAsString()).isEqualTo(status);
		return response;
	}

}
