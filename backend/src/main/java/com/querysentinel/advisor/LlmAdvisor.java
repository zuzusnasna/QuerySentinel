package com.querysentinel.advisor;

import com.querysentinel.advisor.Suggestion.Type;
import com.querysentinel.common.DdlSyntax;
import com.querysentinel.common.QsProperties;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.TableInfo;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 로컬 LLM에 물어 수정안을 만든다. 답은 검증하지 않은 추측이므로, 저장하는 쪽에서 SuggestionGuard와 샌드박스를 거친다. */
@Component
class LlmAdvisor {

	static final String RULE_CODE = "LLM";

	private static final int MAX_TEXT = 500;

	/** 그룹 1은 테이블, 2는 컬럼 목록 */
	private static final List<Pattern> NEW_INDEX = List.of(
			DdlSyntax.compile("CREATE\\s+(?:UNIQUE\\s+)?INDEX\\s+" + DdlSyntax.NAME + "\\s+ON\\s+(" + DdlSyntax.NAME + ")\\s*("
					+ DdlSyntax.COLUMNS + ")"),
			DdlSyntax.compile("ALTER\\s+TABLE\\s+(" + DdlSyntax.NAME + ")\\s+ADD\\s+(?:UNIQUE\\s+)?(?:INDEX|KEY)\\s+"
					+ DdlSyntax.NAME + "\\s*(" + DdlSyntax.COLUMNS + ")"));

	private final OllamaClient ollama;

	private final JsonMapper json;

	private final boolean enabled;

	private final JsonNode format;

	/** 역할 설명과 예시. ml/eval/export_prompt.py가 평가에 쓴 것 그대로 내보낸다. */
	private final List<OllamaClient.Message> examples;

	LlmAdvisor(OllamaClient ollama, JsonMapper json, QsProperties properties) throws IOException {
		this.ollama = ollama;
		this.json = json;
		this.enabled = properties.llm() != null && properties.llm().enabled();
		try (InputStream file = new ClassPathResource("llm/prompt.json").getInputStream()) {
			JsonNode prompt = json.readTree(file);
			this.format = prompt.get("format");
			this.examples = json.convertValue(prompt.get("messages"), new TypeReference<>() {
			});
		}
	}

	/** @param draft 쓸 만한 답이 없으면 null이고, 그 이유가 message에 있다 */
	record Answer(Draft draft, String message) {
	}

	boolean isEnabled() {
		return enabled;
	}

	Answer ask(String sql, Map<String, TableInfo> schema, List<PlanRow> plan) {
		List<OllamaClient.Message> messages = new ArrayList<>(examples);
		messages.add(new OllamaClient.Message("user", question(sql, schema, plan)));
		return read(ollama.chat(messages, format), sql, schema);
	}

	private Answer read(String content, String sql, Map<String, TableInfo> schema) {
		Type type;
		String statement;
		JsonNode answer;
		try {
			answer = json.readTree(content);
			type = Type.valueOf(answer.path("type").asString(""));
			statement = answer.path("statement").asString("").strip().replaceFirst("\\s*;$", "");
		}
		catch (JacksonException | IllegalArgumentException e) {
			throw new LlmException("LLM의 답이 정해진 형식이 아닙니다.");
		}
		if (type == Type.CACHE) {
			return new Answer(null, "로컬 LLM도 인덱스나 재작성으로 고칠 방법을 찾지 못했습니다.");
		}
		if (statement.isEmpty()) {
			throw new LlmException("LLM의 답에 실행할 문장이 없습니다.");
		}
		if (type == Type.REWRITE) {
			return isSame(statement, sql) ? new Answer(null, "로컬 LLM이 원래와 같은 쿼리를 돌려줬습니다.")
					: new Answer(draft(type, null, statement, answer), null);
		}
		for (Pattern pattern : NEW_INDEX) {
			Matcher matcher = pattern.matcher(statement);
			TableInfo table = matcher.matches() ? schema.get(DdlSyntax.tableName(matcher.group(1))) : null;
			if (table != null) {
				List<String> columns = columns(matcher.group(2));
				return table.indexes().stream().anyMatch(index -> index.startsWith(columns))
						? new Answer(null, "로컬 LLM이 이미 있는 인덱스를 제안해 쓰지 않았습니다.")
						: new Answer(draft(type, IndexDdl.create(table, columns), null, answer), null);
			}
		}
		// 허용하지 않는 문장은 그대로 저장해, 안전장치가 거부한 이유를 보여준다
		return new Answer(draft(type, statement, null, answer), null);
	}

	/** IndexInfo와 같은 모양(소문자, 뒤에 " DESC")으로 읽는다. */
	private static List<String> columns(String list) {
		return Pattern.compile("[(,]\\s*`?([\\w$]+)`?\\s*(\\(\\s*\\d+\\s*\\))?\\s*(ASC|DESC)?", Pattern.CASE_INSENSITIVE)
			.matcher(list)
			.results()
			.map(column -> column.group(1).toLowerCase(Locale.ROOT)
					+ (column.group(2) == null ? "" : column.group(2).replaceAll("\\s", ""))
					+ ("DESC".equalsIgnoreCase(column.group(3)) ? " DESC" : ""))
			.toList();
	}

	private static boolean isSame(String rewritten, String sql) {
		return rewritten.replaceAll("[\\s`;]", "").equalsIgnoreCase(sql.replaceAll("[\\s`;]", ""));
	}

	private static Draft draft(Type type, String ddl, String rewrittenSql, JsonNode answer) {
		return new Draft(RULE_CODE, type, ddl, rewrittenSql, null, text(answer, "rationale"),
				text(answer, "expected_improvement"), null);
	}

	private static String text(JsonNode answer, String field) {
		String text = answer.path(field).asString("").strip();
		return text.length() <= MAX_TEXT ? text : text.substring(0, MAX_TEXT) + "…";
	}

	/** ml/eval/run_eval.py의 build_prompt와 같은 모양이다. */
	private String question(String sql, Map<String, TableInfo> schema, List<PlanRow> plan) {
		boolean many = schema.size() > 1;
		List<List<String>> indexes = schema.values().stream()
			.flatMap(table -> table.indexes().stream())
			.map(index -> index.columns().stream().map(column -> many ? index.table() + "." + column : column).toList())
			.toList();
		String hints = LlmHints.diagnose(sql, schema, plan).stream().map(hint -> "- " + hint + "\n").collect(Collectors.joining());
		return "## Schema\n" + schema.values().stream().map(LlmAdvisor::createTable).collect(Collectors.joining("\n"))
				+ "\n\n## Existing indexes (column lists)\n" + json.writeValueAsString(indexes)
				+ "\n\n## Row counts\n" + schema.values().stream()
					.map(table -> table.name() + "=" + table.estimatedRows()).collect(Collectors.joining(", "))
				+ "\n\n## Slow query\n" + sql
				+ "\n\n## EXPLAIN\nselect_type | table | type | possible_keys | key | rows | filtered | Extra\n"
				+ plan.stream().map(LlmAdvisor::planLine).collect(Collectors.joining("\n")) + "\n"
				+ (hints.isEmpty() ? "" : "\n## Diagnosis hints\n" + hints);
	}

	private static String createTable(TableInfo table) {
		List<String> lines = new ArrayList<>();
		table.columns().forEach((column, type) -> lines.add("  " + column + " " + type.toUpperCase(Locale.ROOT)));
		for (IndexInfo index : table.indexes()) {
			String kind = "PRIMARY".equals(index.name()) ? "PRIMARY KEY" : (index.unique() ? "UNIQUE KEY " : "KEY ") + index.name();
			lines.add("  " + kind + " (" + String.join(", ", index.columns()) + ")");
		}
		return "CREATE TABLE " + table.name() + " (\n" + String.join(",\n", lines) + "\n);";
	}


	private static String planLine(PlanRow row) {
		return Stream
			.of(row.selectType(), row.table(), row.accessType(), row.possibleKeys(), row.key(), row.rows(),
					row.filtered(), row.extra())
			.map(value -> value == null ? "NULL" : value.toString())
			.collect(Collectors.joining(" | "));
	}

}
