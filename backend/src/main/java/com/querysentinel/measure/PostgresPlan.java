package com.querysentinel.measure;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code EXPLAIN (ANALYZE, FORMAT JSON)}의 결과. 규칙과 화면이 함께 쓰도록 MySQL의 실행 계획과 같은 이름으로 바꾼다.
 * 원래 표현은 EXPLAIN ANALYZE 원문에서 볼 수 있다.
 */
record PostgresPlan(double timeMs, long rowsExamined, List<PlanRow> rows) {

	private static final JsonMapper JSON = new JsonMapper();

	private static final Set<String> SCANS = Set.of("Seq Scan", "Sample Scan", "Index Scan", "Index Only Scan", "Bitmap Heap Scan",
			"Tid Scan", "Tid Range Scan", "Foreign Scan");

	private static final Pattern EQUALITY = Pattern.compile("(?<![<>!]) = ");

	private static final Pattern RANGE = Pattern.compile(" (<|>|<=|>=|~>=~|~<~) |IS NOT NULL");

	/** 조인 상대나 바깥 쿼리의 값으로 찾는 조건: {@code (user_id = o.user_id)}, {@code = $0} */
	private static final Pattern OTHER_TABLE = Pattern.compile("= (?:\\(?[a-z_][\\w$]*\\.[\\w\"]+|\\$\\d+)");

	static PostgresPlan parse(String json, Map<String, IndexInfo> indexes, Set<String> primaryNames) {
		JsonNode root = JSON.readTree(json).get(0);
		Reader reader = new Reader(indexes, primaryNames);
		reader.visit(root.get("Plan"), "SIMPLE");
		return new PostgresPlan(root.path("Planning Time").asDouble() + root.path("Execution Time").asDouble(),
				Math.round(reader.examined), reader.finish());
	}

	private static final class Reader {

		private final Map<String, IndexInfo> indexes;

		private final Set<String> primaryNames;

		private final List<PlanRow> rows = new ArrayList<>();

		private double examined;

		private boolean sorts;

		private boolean hashes;

		Reader(Map<String, IndexInfo> indexes, Set<String> primaryNames) {
			this.indexes = indexes;
			this.primaryNames = primaryNames;
		}

		void visit(JsonNode node, String selectType) {
			String type = node.path("Node Type").asString("");
			String subplan = node.path("Subplan Name").asString("");
			String select = subplan.startsWith("CTE ") ? "CTE"
					: subplan.startsWith("InitPlan") ? "SUBQUERY"
					: subplan.isEmpty() ? selectType
					// 결과를 해시로 모아 두는 SubPlan은 한 번만 돈다
					: node.path("Actual Loops").asDouble() > 1 ? "DEPENDENT SUBQUERY" : "SUBQUERY";
			if (select.equals("SIMPLE")) {
				sorts |= type.equals("Sort") || type.equals("Incremental Sort");
				hashes |= type.equals("Aggregate") && node.path("Strategy").asString("").equals("Hashed");
			}
			if (SCANS.contains(type) && node.has("Relation Name")) {
				scan(node, type, select);
				return;
			}
			node.path("Plans").forEach(child -> visit(child, select));
		}

		private void scan(JsonNode node, String type, String select) {
			double loops = node.path("Actual Loops").asDouble();
			double returned = node.path("Actual Rows").asDouble();
			double read = returned + node.path("Rows Removed by Filter").asDouble()
					+ node.path("Rows Removed by Index Recheck").asDouble();
			examined += read * loops;

			List<String> keys = new ArrayList<>();
			List<String> conditions = new ArrayList<>();
			usedIndexes(node, keys, conditions);
			String condition = String.join(" AND ", conditions);
			List<String> extra = new ArrayList<>();
			if (node.has("Filter")) {
				extra.add("Using where");
			}
			if (type.equals("Index Only Scan")) {
				extra.add("Using index");
			}
			rows.add(new PlanRow(select, node.path("Alias").asString(node.path("Relation Name").asString()),
					access(type, keys, condition), null, keys.isEmpty() ? null : String.join(",", keys),
					node.path("Plan Rows").asLong(), read == 0 ? null : Math.round(returned / read * 10_000) / 100.0,
					extra.isEmpty() ? null : String.join("; ", extra)));
			// 조건이 바깥 행의 값으로 다시 도는 서브쿼리를 품을 수 있다
			node.path("Plans").forEach(child -> visit(child, select));
		}

		/** Bitmap Heap Scan은 아래에 붙은 Bitmap Index Scan이 인덱스를 쓴다. */
		private void usedIndexes(JsonNode node, List<String> keys, List<String> conditions) {
			if (node.has("Index Name")) {
				String name = node.get("Index Name").asString();
				keys.add(primaryNames.contains(name) ? "PRIMARY" : name);
				if (node.has("Index Cond")) {
					conditions.add(node.get("Index Cond").asString());
				}
			}
			for (JsonNode child : node.path("Plans")) {
				if (child.path("Node Type").asString("").startsWith("Bitmap")) {
					usedIndexes(child, keys, conditions);
				}
			}
		}

		private String access(String type, List<String> keys, String condition) {
			if (keys.isEmpty()) {
				return type.startsWith("Tid") ? "const" : "ALL";
			}
			if (keys.size() > 1) {
				return "index_merge";
			}
			if (condition.isEmpty()) {
				return "index";
			}
			IndexInfo index = indexes.get(keys.getFirst());
			boolean oneRow = index != null && index.unique()
					&& EQUALITY.matcher(condition).results().count() >= index.columns().size() && !condition.contains("ANY (");
			if (oneRow) {
				return OTHER_TABLE.matcher(condition).find() ? "eq_ref" : "const";
			}
			return RANGE.matcher(condition).find() || condition.contains("ANY (") ? "range" : "ref";
		}

		/** MySQL처럼 정렬과 묶기는 가장 먼저 읽는 테이블에 적는다. */
		List<PlanRow> finish() {
			for (int i = 0; i < rows.size(); i++) {
				PlanRow row = rows.get(i);
				if (!row.selectType().equals("SIMPLE")) {
					continue;
				}
				List<String> extra = new ArrayList<>();
				if (row.extra() != null) {
					extra.add(row.extra());
				}
				if (hashes) {
					extra.add("Using temporary");
				}
				if (sorts) {
					extra.add("Using filesort");
				}
				rows.set(i, new PlanRow(row.selectType(), row.table(), row.accessType(), null, row.key(), row.rows(), row.filtered(),
						extra.isEmpty() ? null : String.join("; ", extra)));
				break;
			}
			return List.copyOf(rows);
		}

	}

}
