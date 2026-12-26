package com.querysentinel.advisor;

import com.querysentinel.advisor.ollama.OllamaClient;
import com.querysentinel.common.Engine;
import com.querysentinel.common.QsProperties;
import com.querysentinel.measure.MeasuredValues;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.sandbox.RewriteCheck;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * ml/eval의 평가가 백엔드와 똑같은 질문을 보내고 답을 똑같이 읽도록, 표준 입력의 JSON 한 줄마다 결과 한 줄을 돌려준다.
 * 테스트가 아니라 평가 도구가 실행한다(ml/eval/live/bridge.py).
 */
final class LlmBridge {

	private static final JsonMapper JSON = new JsonMapper();

	private LlmBridge() {
	}

	public static void main(String[] args) throws Exception {
		var in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
		var out = new PrintStream(System.out, true, StandardCharsets.UTF_8);
		// 접속 풀이 남기는 로그가 답에 섞이지 않게 한다
		System.setOut(System.err);
		for (String line = in.readLine(); line != null; line = in.readLine()) {
			Map<String, Object> result;
			try {
				result = answer(JSON.readTree(line));
			}
			catch (RuntimeException e) {
				result = Map.of("error", e.getClass().getSimpleName() + ": " + e.getMessage());
			}
			out.println(JSON.writeValueAsString(result));
		}
	}

	private static Map<String, Object> answer(JsonNode request) throws Exception {
		Engine engine = Engine.valueOf(request.path("engine").asString("MYSQL"));
		String sql = engine.read(request.get("sql").asString());
		if (request.get("op").asString().startsWith("pg")) {
			return PostgresBridge.answer(request, sql);
		}
		Map<String, TableInfo> schema = new LinkedHashMap<>();
		for (JsonNode table : request.get("tables")) {
			schema.put(table.get("name").asString(), JSON.convertValue(table, TableInfo.class));
		}
		List<PlanRow> plan = plan(request);
		return switch (request.get("op").asString()) {
			case "messages" -> messages(sql, schema, measurement(request, schema, plan), attempts(request));
			case "read" -> show(engine, read(request.get("content").asString(), sql, schema, measurement(request, schema, plan), attempts(request)));
			case "feedback" -> feedback(request, schema);
			case "check" -> check(request, sql, schema);
			case "rules" -> rules(request, engine, sql, schema, measurement(request, schema, plan));
			default -> throw new IllegalArgumentException("모르는 op");
		};
	}

	/** 실측하지 않은 문제(ml/eval의 기존 86건)는 시간과 행 수가 0이고, 그러면 백엔드는 실측에 기대는 판단을 하지 않는다. */
	private static Measurement measurement(JsonNode measured, Map<String, TableInfo> schema, List<PlanRow> plan) {
		return new Measurement(1L, Measurement.Kind.CURRENT,
				new MeasuredValues(measured.path("ms").asDouble(0), measured.path("examined").asLong(0), measured.path("rows").asLong(0), plan,
						null, schema.values().stream().flatMap(table -> table.indexes().stream()).toList(), 1));
	}

	private static List<LlmAttempt> attempts(JsonNode request) {
		return JSON.convertValue(request.path("attempts").isArray() ? request.get("attempts") : JSON.createArrayNode(), new TypeReference<>() {
		});
	}

	/** 묻지 않고 끝나면 messages가 없고 그 이유만 있다. */
	private static Map<String, Object> messages(String sql, Map<String, TableInfo> schema, Measurement current, List<LlmAttempt> attempts)
			throws Exception {
		Recorder ollama = new Recorder("{\"type\": \"CACHE\"}");
		LlmAdvisor.Answer answer = advisor(ollama).ask(sql, schema, current, attempts);
		return ollama.asked == null ? Map.of("message", answer.message()) : Map.of("messages", ollama.asked, "format", ollama.format);
	}

	private static Map<String, Object> read(String content, String sql, Map<String, TableInfo> schema, Measurement current,
			List<LlmAttempt> attempts) throws Exception {
		Map<String, Object> result = new LinkedHashMap<>();
		LlmAdvisor.Answer answer = advisor(new Recorder(content)).ask(sql, schema, current, attempts);
		result.put("message", answer.message());
		result.put("gaveUp", answer.gaveUp());
		if (answer.draft() != null) {
			result.put("type", answer.draft().type().name());
			result.put("ddl", answer.draft().ddl());
			result.put("sql", answer.draft().rewrittenSql());
			result.put("rejected", new SuggestionGuard().check(sql, answer.draft().ddl(), answer.draft().rewrittenSql()));
		}
		return result;
	}

	/** 평가 도구가 실행할 수 있게 그 DB의 문법으로 바꾼다. */
	private static Map<String, Object> show(Engine engine, Map<String, Object> answer) {
		if (answer.get("rejected") == null) {
			answer.computeIfPresent("ddl", (key, ddl) -> engine.showDdl((String) ddl));
			answer.computeIfPresent("sql", (key, sql) -> engine.write((String) sql));
		}
		return answer;
	}

	private static Map<String, Object> feedback(JsonNode request, Map<String, TableInfo> schema) {
		JsonNode after = request.path("after");
		boolean measured = after.isObject();
		LlmAttempt attempt = LlmAttempt.of(request.get("content").asString(), request.path("problem").asString(null),
				measured ? measurement(request, schema, plan(request)) : null, measured ? measurement(after, schema, plan(after)) : null);
		return Map.of("content", attempt.content(), "feedback", attempt.feedback());
	}

	private static List<PlanRow> plan(JsonNode node) {
		return JSON.convertValue(node.get("plan"), new TypeReference<>() {
		});
	}

	/** 버릴 임시 스키마에서 재작성의 뜻이 같은지 비교한다. */
	private static Map<String, Object> check(JsonNode request, String sql, Map<String, TableInfo> schema) throws Exception {
		String scratch = request.get("scratch").asString();
		String rewritten = Engine.valueOf(request.path("engine").asString("MYSQL")).read(request.get("rewritten").asString());
		try (var connection = java.sql.DriverManager.getConnection(request.get("url").asString() + scratch, request.path("user").asString("root"), request.get("password").asString())) {
			return Map.of("edges", RewriteCheck.compare(connection, scratch, schema.keySet(), sql, rewritten, 30).name(),
					"changesOrder", RewriteCheck.changesOrder(sql, rewritten));
		}
	}

	private static Map<String, Object> rules(JsonNode request, Engine engine, String sql, Map<String, TableInfo> schema, Measurement current) {
		JsonNode matching = request.path("matching");
		List<Map<String, Object>> drafts = new ArrayList<>();
		for (Draft draft : new RuleAdvisor()
			.advise(new AdvisorInput(sql, schema, null, current, matching.isNumber() ? matching.asLong() : null))) {
			Map<String, Object> each = new LinkedHashMap<>();
			each.put("rule", draft.ruleCode());
			each.put("type", draft.type().name());
			each.put("ddl", draft.ddl());
			each.put("sql", draft.rewrittenSql());
			String table = draft.ddl() == null || engine == Engine.MYSQL ? null : new SuggestionGuard().indexedTable(draft.ddl());
			if (table != null) {
				each.put("ddl", IndexDdl.forPostgresLike(draft.ddl(), sql, schema.get(table)));
			}
			drafts.add(show(engine, each));
		}
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("drafts", drafts);
		result.put("countSql", engine.write(RowPrediction.countSql(com.querysentinel.query.SelectParser.parse(sql).select())));
		return result;
	}

	private static LlmAdvisor advisor(OllamaClient ollama) throws Exception {
		return new LlmAdvisor(ollama, JSON);
	}

	private static final QsProperties PROPERTIES = new QsProperties(null, null, null, null, null, null, null, null,
			new QsProperties.Llm(true, "http://127.0.0.1:1", "m", 5));

	/** 묻는 대신 질문을 받아 두고, 정해 둔 답을 돌려준다. */
	private static final class Recorder extends OllamaClient {

		private final String reply;

		private List<Message> asked;

		private JsonNode format;

		Recorder(String reply) {
			super(PROPERTIES, JSON);
			this.reply = reply;
		}

		@Override
		public String chat(List<Message> messages, JsonNode format) {
			this.asked = messages;
			this.format = format;
			return reply;
		}

	}

}
