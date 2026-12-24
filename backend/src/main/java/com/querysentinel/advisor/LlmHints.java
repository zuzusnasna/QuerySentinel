package com.querysentinel.advisor;

import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.SelectParser;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** EXPLAIN과 쿼리에서 읽을 수 있는 가능한 원인. ml/eval의 평가도 이 클래스가 만든 문장을 쓴다. */
final class LlmHints {

	/** 기존 인덱스로 테이블의 이 비율 이상을 읽으면 인덱스를 더 만들어도 소용없다고 본다. */
	private static final double CACHE_RATIO = 0.25;

	/** 인덱스로 찾은 행 중 이 비율(%)도 남지 않으면 나머지 조건도 인덱스에 넣을 만하다고 본다. */
	private static final double LOW_FILTERED = 50;

	private static final int BIG_OFFSET = 10_000;

	private static final Pattern NUMBER_EQUALS = pattern("\\b(\\w+)`?\\s*=\\s*(\\d+)\\b(?!['\"])");

	private static final Pattern LEADING_WILDCARD = pattern("LIKE\\s+'%");

	private static final Pattern PREFIX_LIKE = pattern("\\b(\\w+)`?\\s+LIKE\\s+'[^%_']");

	private static final Pattern OFFSET = pattern("OFFSET\\s+(\\d+)");

	private static final Pattern HAVING = pattern(
			"(?s)\\bGROUP\\s+BY\\s+(.+?)\\s+HAVING\\s+(?:`?\\w+`?\\.)?`?(\\w+)`?\\s*(?:=|<|>|IN\\b|BETWEEN\\b|LIKE\\b)");

	private static final Pattern NOT_IN = pattern("\\bNOT\\s+IN\\b");

	private static final Pattern AGGREGATE = pattern("\\b(?:SUM|MAX|MIN|AVG)\\(\\s*(?:`?(\\w+)`?\\.)?`?(\\w+)`?\\s*\\)");

	private static final Pattern EQUALITY = pattern("\\b(\\w+)`?\\s*=\\s*(?:\\d+|'[^']*')");

	private static final Pattern RANGE = pattern("\\b(\\w+)`?\\s*(?:>=|<=|>|<)\\s*(?:\\d+|'[^']*')|\\b(\\w+)`?\\s+BETWEEN\\b");

	private LlmHints() {
	}

	/** @param sortsUnion UNION의 결과를 정렬하는 쿼리. 임시 테이블과 filesort는 인덱스로 없앨 수 없다 */
	private record Shape(boolean filteredGroup, boolean onlyRange, boolean sortsUnion) {
	}

	static Set<String> diagnose(String sql, Map<String, TableInfo> schema, List<PlanRow> plan) {
		Set<String> hints = new LinkedHashSet<>();
		boolean wildcard = LEADING_WILDCARD.matcher(sql).find();
		fromQuery(sql, schema, wildcard, hints);
		List<TableUsage> usages = QueryShapeAnalyzer.analyze(SelectParser.parse(sql).select(), schema);
		Map<String, TableInfo> aliases = new HashMap<>(schema);
		usages.forEach(usage -> aliases.put(usage.alias, schema.get(usage.table)));
		LlmShapeHints.add(sql, schema, hints);
		boolean sortsUnion = hints.stream().anyMatch(hint -> hint.contains("UNION ALL"));
		LlmUsageHints.add(sql, schema, usages, plan, hints);
		boolean filteredGroup = usages.stream().anyMatch(usage -> !usage.group.isEmpty() && !(usage.equality.isEmpty() && usage.listed.isEmpty()));
		boolean onlyRange = usages.stream().allMatch(usage -> usage.equality.isEmpty() && usage.listed.isEmpty())
				&& usages.stream().anyMatch(usage -> !usage.range.isEmpty());
		for (PlanRow row : plan) {
			fromPlan(sql, isPostgres(schema) ? withCandidates(sql, row, usages, schema) : row, aliases.get(row.table()), wildcard, new Shape(filteredGroup, onlyRange, sortsUnion), hints);
		}
		return isPostgres(schema) ? forPostgres(hints) : hints;
	}

	/** 기본 키 순서로 행을 저장하지 않는 것은 PostgreSQL뿐이다. */
	static boolean isPostgres(Map<String, TableInfo> schema) {
		return schema.values().stream().anyMatch(table -> !table.clustered());
	}

	/** PostgreSQL의 실행 계획에는 쓸 수 있었던 인덱스가 나오지 않아, 조건의 컬럼으로 시작하는 인덱스를 적는다. */
	private static PlanRow withCandidates(String sql, PlanRow row, List<TableUsage> usages, Map<String, TableInfo> schema) {
		String candidates = usages.stream().filter(usage -> usage.alias.equalsIgnoreCase(row.table()))
			.flatMap(usage -> schema.get(usage.table).indexes().stream().filter(index -> {
				String first = index.columns().getFirst().replace(" DESC", "");
				// 언어 순서의 보통 인덱스는 앞부분 검색에 쓸 수 없다
				return !IndexDdl.isLiked(first, sql) && (usage.equality.contains(first) || usage.range.contains(first) || usage.join.contains(first));
			}))
			.map(IndexInfo::name).distinct().collect(Collectors.joining(","));
		return new PlanRow(row.selectType(), row.table(), row.accessType(), candidates, row.key(), row.rows(), row.filtered(), row.extra());
	}

	private static Set<String> forPostgres(Set<String> hints) {
		return hints.stream()
			// PostgreSQL은 (a, b) < (x, y)를 인덱스로 찾는다
			.filter(hint -> !hint.startsWith("MySQL cannot search an index with the row comparison"))
			.map(hint -> hint.contains("exists but is not used. Look for a function")
					? hint.replaceFirst("exists but is not used\\..*", "exists, but the planner reads the whole table because too many rows match that column alone. An index with more of the condition columns, or with every column the query uses, is needed.")
					: hint)
			.map(hint -> hint.replace("MySQL", "PostgreSQL").replace('`', '"').replaceAll("INTERVAL (\\d+) ([A-Z]+)", "INTERVAL '$1 $2'"))
			.collect(Collectors.toCollection(LinkedHashSet::new));
	}

	/** 인덱스나 재작성으로 고칠 수 없다고 이미 알려 줬는지. 그러면 고칠 수 없다는 답을 의심하지 않는다. */
	static boolean saysUnfixable(Set<String> hints) {
		return hints.stream().anyMatch(hint -> hint.endsWith("recommend caching."));
	}

	private static void fromQuery(String sql, Map<String, TableInfo> schema, boolean wildcard, Set<String> hints) {
		NUMBER_EQUALS.matcher(sql).results().filter(match -> isString(schema, match.group(1))).forEach(match -> hints.add(
				"Column %s is a string type but is compared with the number %s (implicit cast). Quote the literal; do not add an index."
					.formatted(match.group(1), match.group(2))));
		if (wildcard) {
			hints.add("LIKE with a leading % cannot use a B-tree index, and any prefix rewrite changes the result. No index or rewrite fixes it; recommend caching.");
		}
		var offset = OFFSET.matcher(sql);
		if (LlmShapeHints.deferredJoin(sql, schema) instanceof String rewrite) {
			hints.add(rewrite);
		}
		else if (offset.find() && Double.parseDouble(offset.group(1)) >= BIG_OFFSET) {
			hints.add("A large OFFSET reads and discards all skipped rows even with an index. Use keyset pagination (WHERE id < last_seen_id) instead of a new index.");
		}
		var having = HAVING.matcher(sql);
		if (having.find() && List.of(having.group(1).split("\\W+")).contains(having.group(2))) {
			hints.add("HAVING filters %s only after every group has been built, although it is a grouping column. Move that condition to WHERE so only the matching rows are read; the result is the same."
				.formatted(having.group(2)));
		}
	}

	private static void fromPlan(String sql, PlanRow row, TableInfo table, boolean wildcard, Shape shape,
			Set<String> hints) {
		boolean candidate = isPresent(row.possibleKeys());
		boolean used = isPresent(row.key());
		String name = row.table();
		if ("ALL".equals(row.accessType()) && !candidate && !used && table != null) {
			hints.add(name + ": full table scan and no candidate index.");
			PREFIX_LIKE.matcher(sql).results()
				.filter(match -> !wildcard && table.columns().containsKey(match.group(1).toLowerCase(Locale.ROOT)))
				.forEach(match -> hints.add(
					"LIKE 'abc%%' without a leading %% is a range on %s, so a B-tree index on that column works. Keep the condition as it is and add the index."
						.formatted(match.group(1))));
		}
		if ("ALL".equals(row.accessType()) && candidate && !used) {
			hints.add("%s: candidate index %s exists but is not used. Look for a function, arithmetic or type mismatch on the indexed column."
				.formatted(name, row.possibleKeys()));
		}
		if (row.selectType() != null && row.selectType().contains("DEPENDENT SUBQUERY")
				&& (!used || "index".equals(row.accessType()))) {
			hints.add(NOT_IN.matcher(sql).find()
					? "The subquery on %s runs once per outer row with a full scan. Add an index on its correlation column (the column joined to the outer table); a NOT IN subquery can alternatively be rewritten as NOT EXISTS / LEFT JOIN."
						.formatted(name)
					: "The subquery on %s runs once per outer row with a full scan because its correlation column (the column joined to the outer table) has no index. Rewriting EXISTS / IN / JOIN does not remove the scan; add an index on that column of %s."
						.formatted(name, name));
		}
		if (row.extraContains("filesort") && !shape.sortsUnion() && !LlmUsageHints.sortsByCalculation(sql)) {
			hints.add("filesort: a composite index (equality columns first, then the sort column) removes the sort.");
		}
		if (row.extraContains("temporary") && !shape.sortsUnion()) {
			// 등치 조건이 없으면 그룹 컬럼으로 시작하는 인덱스는 범위를 좁히지 못한다
			hints.add(shape.filteredGroup()
					? "Temporary table: put the column compared with = or IN first in the index and the grouping column after it. An index starting with the grouping column still reads the whole table."
					: shape.onlyRange()
					? "Temporary table: grouping is cheap once few rows are left. WHERE has only a range condition, so the index must start with that range column; an index starting with the grouping column still reads the whole table."
					: "Temporary table: an index on the grouping column avoids it.");
		}
		if ("index".equals(row.accessType()) && row.extraContains("Using where") && used && !wildcard) {
			hints.add("Full scan of index %s with a WHERE filter: the filtered column is not the leading column of that index. The filtered column needs its own index starting with it."
				.formatted(row.key()));
		}
		if (List.of("ref", "range").contains(String.valueOf(row.accessType())) && used && table != null
				&& table.estimatedRows() > 0 && row.rows() != null) {
			fromIndexUse(sql, row, table, hints);
		}
	}

	private static void fromIndexUse(String sql, PlanRow row, TableInfo table, Set<String> hints) {
		double ratio = (double) row.rows() / table.estimatedRows();
		if (ratio >= CACHE_RATIO && !row.extraContains("filesort")) {
			String percent = Math.round(ratio * 100) + "%";
			hints.add(hasRangeFirstIndex(sql, table)
					? "Index %s reads about %s of %s because its leading column is a range condition while an equality-condition column comes after it. Put the equality columns before the range column in a new composite index."
						.formatted(row.key(), percent, row.table())
					: "Index %s already reads about %s of %s. Another index cannot reduce that much; recommend caching."
						.formatted(row.key(), percent, row.table()));
		}
		else if (AGGREGATE.matcher(sql).results().anyMatch(each -> isColumnOf(row, table, each.group(1), each.group(2))) && !row.extraContains("Using index")) {
			hints.add("Index %s is used but every matching row is still fetched from the table (Extra lacks 'Using index'). A composite index that also includes the aggregated column makes it index-only."
				.formatted(row.key()));
		}
		else if ("ref".equals(row.accessType()) && row.extraContains("Using where") && !row.extraContains("filesort")
				&& row.filtered() != null && row.filtered() < LOW_FILTERED) {
			hints.add("Index %s finds the rows, but only %d%% of them pass the remaining conditions. A composite index that starts with the columns of %s and then adds the remaining filtered column reads only those rows."
				.formatted(row.key(), Math.round(row.filtered()), row.key()));
		}
	}

	/** 복합 인덱스의 앞 컬럼이 범위 조건이고 뒤 컬럼이 등치 조건인지 */
	private static boolean hasRangeFirstIndex(String sql, TableInfo table) {
		Set<String> equal = new HashSet<>();
		EQUALITY.matcher(sql).results().forEach(match -> equal.add(match.group(1)));
		Set<String> ranged = new HashSet<>();
		RANGE.matcher(sql).results().forEach(match -> ranged.add(match.group(1) != null ? match.group(1) : match.group(2)));
		return table.indexes().stream().map(IndexInfo::columns).anyMatch(columns -> columns.size() >= 2
				&& ranged.contains(columns.get(0)) && columns.stream().skip(1).anyMatch(equal::contains));
	}

	private static boolean isColumnOf(PlanRow row, TableInfo table, String qualifier, String column) {
		return (qualifier == null || qualifier.equalsIgnoreCase(row.table())) && table.columns().containsKey(column.toLowerCase(Locale.ROOT));
	}

	private static boolean isString(Map<String, TableInfo> schema, String column) {
		return schema.values().stream()
			.map(table -> table.columns().get(column.toLowerCase(Locale.ROOT)))
			.anyMatch(type -> "varchar".equals(type) || "char".equals(type));
	}

	private static boolean isPresent(String key) {
		return key != null && !key.isEmpty();
	}

	private static Pattern pattern(String regex) {
		return Pattern.compile(regex, Pattern.CASE_INSENSITIVE);
	}

}
