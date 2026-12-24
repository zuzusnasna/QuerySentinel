package com.querysentinel.advisor;

import com.querysentinel.advisor.Suggestion.Type;
import com.querysentinel.common.DdlSyntax;
import com.querysentinel.common.Engine;
import com.querysentinel.common.QsProperties;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.InvalidSqlException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
import tools.jackson.databind.node.ObjectNode;

/** 로컬 LLM에 물어 수정안을 만든다. 답은 검증하지 않은 추측이므로, 저장하는 쪽에서 SuggestionGuard와 샌드박스를 거친다. */
@Component
class LlmAdvisor {

	static final String RULE_CODE = "LLM";

	private static final int MAX_TEXT = 500;

	private static final int WIDE_TABLE = 25;

	/** PostgresSchema가 규칙에 맞춰 바꾼 이름을 되돌린다. */
	private static final Map<String, String> POSTGRES_TYPES = Map.of("tinyint", "boolean", "json", "jsonb", "decimal", "numeric");

	private static final String POSTGRES = "## Database\nPostgreSQL. Write PostgreSQL syntax: INTERVAL '7 days', no backticks and no MySQL functions.\n\n";

	/** 결과에 영향이 없고 안전장치가 받지 않는 꾸밈 */
	private static final Pattern INDEX_OPTIONS = DdlSyntax.compile("(?<=INDEX)\\s+CONCURRENTLY\\b|(?<=INDEX)\\s+IF\\s+NOT\\s+EXISTS\\b|\\s+USING\\s+btree\\b");

	/** 돌려주는 행보다 이만큼 많이 읽으면, 고칠 방법이 없다는 답을 받아들이지 않고 다시 묻는다. */
	private static final int WASTEFUL_RATIO = 10;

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

	/** 다시 물을 때 쓴다. 고칠 수 있는 쿼리인데도 거의 늘 포기(CACHE)로 답해 기회를 버리므로 그 답을 뺀다. */
	private final JsonNode fixesOnly;

	/** 역할 설명과 예시. ml/eval/export_prompt.py가 평가에 쓴 것 그대로 내보낸다. */
	private final List<OllamaClient.Message> examples;

	LlmAdvisor(OllamaClient ollama, JsonMapper json, QsProperties properties) throws IOException {
		this.ollama = ollama;
		this.json = json;
		this.enabled = properties.llm() != null && properties.llm().enabled();
		try (InputStream file = new ClassPathResource("llm/prompt.json").getInputStream()) {
			JsonNode prompt = json.readTree(file);
			this.format = prompt.get("format");
			ObjectNode fixes = (ObjectNode) format.deepCopy();
			((ObjectNode) fixes.get("properties").get("type")).set("enum", json.valueToTree(List.of(Type.INDEX, Type.REWRITE)));
			this.fixesOnly = fixes;
			this.examples = json.convertValue(prompt.get("messages"), new TypeReference<>() {
			});
		}
	}

	/**
	 * @param draft 쓸 만한 답이 없으면 null이고, 그 이유가 message에 있다
	 * @param content 모델이 낸 답 그대로
	 * @param gaveUp 고칠 방법이 없다고 답했으면 참
	 */
	record Answer(Draft draft, String message, String content, boolean gaveUp) {
	}

	boolean isEnabled() {
		return enabled;
	}

	/** @param attempts 앞서 물어 쓸 수 없던 답들. 처음 물으면 비어 있다 */
	Answer ask(String sql, Map<String, TableInfo> schema, Measurement current, List<LlmAttempt> attempts) {
		if (returnsWhatItReads(current)) {
			return new Answer(null, "읽은 %,d행 중 %,d행이 그대로 결과에 나갑니다. 인덱스나 재작성으로는 줄일 수 없으니, 필요한 행만 가져오도록 조건이나 LIMIT을 검토하세요."
				.formatted(current.getRowsExamined(), current.getRowsReturned()), null, true);
		}
		List<OllamaClient.Message> messages = new ArrayList<>(examples);
		messages.add(new OllamaClient.Message("user", question(sql, schema, current)));
		for (LlmAttempt attempt : attempts) {
			messages.add(new OllamaClient.Message("assistant", attempt.content()));
			messages.add(new OllamaClient.Message("user", attempt.feedback()));
		}
		boolean fixable = isWasteful(current) && !LlmHints.saysUnfixable(LlmHints.diagnose(sql, schema, current.getPlan()));
		Answer answer = read(ollama.chat(messages, fixable && !attempts.isEmpty() ? fixesOnly : format), sql, schema);
		if (answer.draft() != null && attempts.stream().anyMatch(attempt -> isRepeated(answer, read(attempt.content(), sql, schema)))) {
			return unusable("로컬 LLM이 이미 시험한 답을 다시 냈습니다.", answer.content());
		}
		return answer.gaveUp() && fixable && attempts.isEmpty()
				? unusable("로컬 LLM이 고칠 방법이 없다고(CACHE) 답했지만, %,d행만 돌려주면서 훨씬 많이 읽는 쿼리라 인덱스나 재작성으로 줄일 여지가 있습니다."
					.formatted(current.getRowsReturned()), answer.content())
				: answer;
	}

	/** 서브쿼리가 읽은 행은 다 세지 않을 수 있어, 서브쿼리가 없는 쿼리만 본다. */
	private static boolean returnsWhatItReads(Measurement current) {
		return current.getRowsExamined() > 0 && current.getRowsReturned() * 2 >= current.getRowsExamined()
				&& current.getPlan().stream().allMatch(row -> "SIMPLE".equals(row.selectType()) && !row.isDerived());
	}

	private static boolean isWasteful(Measurement current) {
		return current.isRowsPartial() || current.getRowsExamined() > WASTEFUL_RATIO * Math.max(current.getRowsReturned(), 1);
	}

	private Answer read(String content, String sql, Map<String, TableInfo> schema) {
		Type type;
		String statement;
		JsonNode answer;
		try {
			answer = json.readTree(content);
			type = Type.valueOf(answer.path("type").asString(""));
			statement = answer.path("statement").asString("").strip().replaceFirst("\\s*;$", "");
			if (LlmHints.isPostgres(schema)) {
				statement = Engine.POSTGRES.read(statement.replace('`', '"'));
				statement = type == Type.INDEX ? INDEX_OPTIONS.matcher(statement).replaceAll("") : statement;
			}
		}
		catch (InvalidSqlException e) {
			return unusable(e.getMessage(), content);
		}
		catch (JacksonException | IllegalArgumentException e) {
			return unusable("LLM의 답이 정해진 형식이 아닙니다.", content);
		}
		if (type == Type.CACHE) {
			return new Answer(null, "로컬 LLM도 인덱스나 재작성으로 고칠 방법을 찾지 못했습니다.", content, true);
		}
		if (statement.isEmpty()) {
			return unusable("LLM의 답에 실행할 문장이 없습니다.", content);
		}
		if (type == Type.REWRITE) {
			return isSame(statement, sql) ? unusable("로컬 LLM이 원래와 같은 쿼리를 돌려줬습니다.", content)
					: new Answer(draft(type, null, statement, answer), null, content, false);
		}
		for (Pattern pattern : NEW_INDEX) {
			Matcher matcher = pattern.matcher(statement);
			TableInfo table = matcher.matches() ? schema.get(DdlSyntax.tableName(matcher.group(1))) : null;
			if (table != null) {
				List<String> columns = columns(matcher.group(2));
				List<String> unknown = columns.stream().map(column -> column.replaceAll("[ (].*", "")).filter(column -> !table.columns().containsKey(column)).toList();
				if (!unknown.isEmpty()) {
					List<String> known = columns.stream().filter(column -> table.columns().containsKey(column.replaceAll("[ (].*", ""))).toList();
					return unusable("%s 테이블에 없는 컬럼입니다: %s.".formatted(table.name(), String.join(", ", unknown))
							+ (known.isEmpty() || table.indexes().stream().anyMatch(index -> index.startsWith(known)) ? ""
									: " 이 컬럼을 빼면 " + IndexDdl.create(table, known) + "입니다."), content);
				}
				String created = IndexDdl.create(table, columns);
				String ddl = LlmHints.isPostgres(schema) ? IndexDdl.forPostgresLike(created, sql, table) : created;
				// 앞부분 검색용 연산자 클래스를 붙인 인덱스는 같은 컬럼의 보통 인덱스와 다르다
				return ddl.equals(created) && table.indexes().stream().anyMatch(index -> index.startsWith(columns))
						? unusable("로컬 LLM이 이미 있는 인덱스를 제안해 쓰지 않았습니다.", content)
						: new Answer(draft(type, ddl, null, answer), null, content, false);
			}
		}
		// 허용하지 않는 문장은 그대로 저장해, 안전장치가 거부한 이유를 보여준다
		return new Answer(draft(type, statement, null, answer), null, content, false);
	}

	private static boolean isRepeated(Answer answer, Answer previous) {
		Draft tried = previous.draft();
		return tried != null && isSame(statement(answer.draft()), statement(tried));
	}

	private static String statement(Draft draft) {
		return draft.ddl() == null ? draft.rewrittenSql() : draft.ddl();
	}

	private static Answer unusable(String message, String content) {
		return new Answer(null, message, content, false);
	}

	/** IndexInfo와 같은 모양(소문자, 뒤에 " DESC")으로 읽는다. */
	private static List<String> columns(String list) {
		return Pattern.compile("[(,]\\s*`?([\\w$]+)`?\\s*(\\(\\s*\\d+\\s*\\))?\\s*(ASC|DESC)?\\s*(?:NULLS\\s+(FIRST|LAST))?", Pattern.CASE_INSENSITIVE)
			.matcher(list)
			.results()
			.map(column -> {
				boolean descending = "DESC".equalsIgnoreCase(column.group(3));
				// PostgreSQL은 오름차순이면 NULL을 뒤에, 내림차순이면 앞에 둔다. 그와 다를 때만 적는다
				String nulls = (descending ? "LAST" : "FIRST").equalsIgnoreCase(column.group(4)) ? " NULLS " + column.group(4).toUpperCase(Locale.ROOT) : "";
				return column.group(1).toLowerCase(Locale.ROOT) + (column.group(2) == null ? "" : column.group(2).replaceAll("\\s", ""))
						+ (descending ? " DESC" : "") + nulls;
			})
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

	private String question(String sql, Map<String, TableInfo> schema, Measurement current) {
		List<PlanRow> plan = current.getPlan();
		boolean many = schema.size() > 1;
		List<List<String>> indexes = schema.values().stream()
			.flatMap(table -> table.indexes().stream())
			.map(index -> index.columns().stream().map(column -> many ? index.table() + "." + column : column).toList())
			.toList();
		String hints = LlmHints.diagnose(sql, schema, plan).stream().map(hint -> "- " + hint + "\n").collect(Collectors.joining());
		boolean postgres = LlmHints.isPostgres(schema);
		return (postgres ? POSTGRES : "") + "## Schema\n" + schema.values().stream().map(table -> createTable(table, sql)).collect(Collectors.joining("\n"))
				+ "\n\n## Existing indexes (column lists)\n" + json.writeValueAsString(indexes)
				+ "\n\n## Row counts\n" + schema.values().stream()
					.map(table -> table.name() + "=" + table.estimatedRows()).collect(Collectors.joining(", "))
				+ "\n\n## Slow query\n" + (postgres ? Engine.POSTGRES.write(sql) : sql)
				+ "\n\n## EXPLAIN\n" + planTable(plan) + "\n"
				+ (hints.isEmpty() ? "" : "\n## Diagnosis hints\n" + hints);
	}

	/** 컬럼이 많은 테이블은 쿼리와 인덱스에 나오는 컬럼만 보낸다. 모두 보내면 모델이 읽을 수 있는 길이를 넘는다. */
	private static String createTable(TableInfo table, String sql) {
		Set<String> used = Stream
			.concat(Stream.of(sql.toLowerCase(Locale.ROOT).split("[^\\w$]+")), table.indexes().stream().flatMap(index -> index.columns().stream()))
			.map(name -> name.replaceAll("\\W.*", ""))
			.collect(Collectors.toSet());
		boolean wide = table.columns().size() > WIDE_TABLE;
		List<String> lines = new ArrayList<>();
		table.columns().forEach((column, type) -> {
			if (!wide || used.contains(column)) {
				lines.add("  " + column + " " + (table.clustered() ? type : POSTGRES_TYPES.getOrDefault(type, type)).toUpperCase(Locale.ROOT));
			}
		});
		int omitted = table.columns().size() - lines.size();
		for (IndexInfo index : table.indexes()) {
			String kind = "PRIMARY".equals(index.name()) ? "PRIMARY KEY" : (index.unique() ? "UNIQUE KEY " : "KEY ") + index.name();
			lines.add("  " + kind + " (" + String.join(", ", index.columns()) + ")");
		}
		return "CREATE TABLE " + table.name() + " (\n" + String.join(",\n", lines) + "\n);"
				+ (omitted == 0 ? "" : " -- " + omitted + " columns not used by the query are omitted");
	}

	static String planTable(List<PlanRow> plan) {
		return "select_type | table | type | possible_keys | key | rows | filtered | Extra\n"
				+ plan.stream().map(LlmAdvisor::planLine).collect(Collectors.joining("\n"));
	}

	private static String planLine(PlanRow row) {
		return Stream
			.of(row.selectType(), row.table(), row.accessType(), row.possibleKeys(), row.key(), row.rows(),
					row.filtered(), row.extra())
			.map(value -> value == null ? "NULL" : value.toString())
			.collect(Collectors.joining(" | "));
	}

}
