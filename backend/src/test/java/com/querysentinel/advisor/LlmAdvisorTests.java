package com.querysentinel.advisor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.querysentinel.common.QsProperties;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.TableInfo;
import java.io.InputStream;
import java.net.InetAddress;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.core.type.TypeReference;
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
	void missingStatementIsError() {
		assertThatThrownBy(() -> ask("REWRITE", " ")).isInstanceOf(LlmException.class);
	}

	@Test
	void sameQueryIsNotFix() throws Exception {
		assertThat(ask("REWRITE", "select id from `orders`  where user_id = 1;").draft()).isNull();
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

	/** 평가에 쓴 힌트와 백엔드의 힌트가 달라지면, 평가 점수가 백엔드의 품질을 말해 주지 못한다. */
	@ParameterizedTest(name = "{0}")
	@MethodSource("evaluatedCases")
	void hintsMatchEvaluation(String id, JsonNode each) {
		Map<String, TableInfo> schema = new LinkedHashMap<>();
		for (JsonNode table : each.get("tables")) {
			schema.put(table.get("name").asString(), JSON.convertValue(table, TableInfo.class));
		}
		List<PlanRow> plan = JSON.convertValue(each.get("plan"), new TypeReference<>() {
		});
		List<String> hints = JSON.convertValue(each.get("hints"), new TypeReference<>() {
		});
		assertThat(LlmHints.diagnose(each.get("query").asString(), schema, plan)).containsExactlyElementsOf(hints);
	}

	static Stream<Object[]> evaluatedCases() throws Exception {
		try (InputStream file = LlmAdvisorTests.class.getResourceAsStream("/llm/hints.json")) {
			return JSON.readTree(file).valueStream().map(each -> new Object[] { each.get("id").asString(), each }).toList().stream();
		}
	}

	private static LlmAdvisor.Answer ask(String type, String statement) throws Exception {
		QsProperties properties = properties("http://127.0.0.1:1");
		OllamaClient fake = new OllamaClient(properties, JSON) {
			@Override
			String chat(List<Message> messages, JsonNode format) {
				return JSON.writeValueAsString(Map.of("type", type, "statement", statement));
			}
		};
		return new LlmAdvisor(fake, JSON, properties).ask("SELECT id FROM orders WHERE user_id = 1", SCHEMA, List.of());
	}

	private static QsProperties properties(String url) {
		return new QsProperties(null, null, null, null, null, null, null, null, new QsProperties.Llm(true, url, "m", 5));
	}

}
