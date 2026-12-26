package com.querysentinel.advisor;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.querysentinel.common.Engine;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.TableInfo;
import tools.jackson.databind.json.JsonMapper;

/** 로컬 LLM에 보낼 질문을 만든다. 형식은 ml/eval의 평가와 같아야 한다. */
final class LlmPrompt {

	private static final int WIDE_TABLE = 25;
	/** PostgresSchema가 규칙에 맞춰 바꾼 이름을 되돌린다. */
	private static final Map<String, String> POSTGRES_TYPES = Map.of("tinyint", "boolean", "json", "jsonb", "decimal", "numeric");
	private static final String POSTGRES = "## Database\nPostgreSQL. Write PostgreSQL syntax: INTERVAL '7 days', no backticks and no MySQL functions.\n\n";

	private LlmPrompt() {
	}

	static String question(JsonMapper json, String sql, Map<String, TableInfo> schema, Measurement current) {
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
				+ plan.stream().map(LlmPrompt::planLine).collect(Collectors.joining("\n"));
	}

	private static String planLine(PlanRow row) {
		return Stream
			.of(row.selectType(), row.table(), row.accessType(), row.possibleKeys(), row.key(), row.rows(),
					row.filtered(), row.extra())
			.map(value -> value == null ? "NULL" : value.toString())
			.collect(Collectors.joining(" | "));
	}

}
