package com.querysentinel.advisor;

import com.querysentinel.advisor.TableUsage.SortColumn;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.SelectParser;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.PlainSelect;

/** 구문 트리에서 읽은 테이블별 조건으로 만드는 힌트. 정규식으로는 별칭, 조인, 서브쿼리를 구별할 수 없다. */
final class LlmUsageHints {

	/** 이보다 적게 읽는 테이블은 더 줄일 것이 없다. */
	private static final long FEW_ROWS = 1_000;

	private static final Pattern NULL_DEFAULT = LlmHints.pattern("^(?:COALESCE|IFNULL)\\s*\\(");

	private static final Pattern PREFIX = LlmHints.pattern("^(?:LEFT\\s*\\(|SUBSTR(?:ING)?\\s*\\([^,]+,\\s*1\\s*,)");

	/** 글자 중간 검색과 나머지 연산 */
	private static final Pattern SCATTERED = LlmHints.pattern("^(?:LOCATE|INSTR|POSITION|MOD)\\s*\\(|^[\\w.`]+ (?:%|MOD) \\d+$");

	/** 해마다 되풀이되는 월, 일, 시, 요일 */
	private static final Pattern POSTGRES_REPEATED = LlmHints.pattern("^(?:EXTRACT\\s*\\(\\s*|DATE_PART\\s*\\(\\s*')(?:MONTH|DAY|HOUR|MINUTE|DOW|ISODOW|DOY|WEEK|QUARTER)\\b|^TO_CHAR\\s*\\([^,]+,\\s*'(?:MM|DD|HH|MI|D|DY|DAY|MON|MONTH|WW|IW)\\b");

	private static final Pattern FENCE = LlmHints.pattern("(?<!LIMIT \\d{1,9}) OFFSET 0\\s*\\)");

	private static final Pattern DISTANCE = LlmHints.pattern("^ABS\\s*\\(");

	private static final Pattern DATE_DISTANCE = LlmHints.pattern("^DATEDIFF\\s*\\(");

	private static final Pattern INTERVAL = LlmHints.pattern("\\bINTERVAL\\b");

	private static final Pattern AGGREGATES = LlmHints.pattern("\\b(?:COUNT|SUM|AVG|MIN|MAX)\\s*\\(");

	private static final Set<String> LONG_TEXTS = Set.of("text", "mediumtext", "longtext", "json");

	/** 이보다 많은 컬럼을 담은 인덱스는 쓰기 부담이 커서 권하지 않는다. */
	private static final int MAX_COVERING_COLUMNS = 5;

	private static final Pattern LIMIT = LlmHints.pattern("\\bLIMIT\\s+\\d");

	private static final Pattern ROW_NUMBER = LlmHints.pattern("\\bROW_NUMBER\\s*\\(\\s*\\)\\s*OVER\\s*\\(\\s*PARTITION\\s+BY\\b");

	private static final Pattern NO_INDEX_SEARCH = LlmHints.pattern("\\bREGEXP\\b|\\bRLIKE\\b|->>?\\s*'|\\bJSON_(?:EXTRACT|VALUE|CONTAINS)\\s*\\(");

	private static final Pattern NO_POSTGRES_SEARCH = LlmHints.pattern(NO_INDEX_SEARCH.pattern() + "|\\bILIKE\\b|\\bSIMILAR\\s+TO\\b|[^!]~\\*?\\s*'|@>|<@|&&");

	/** PostgreSQL은 대소문자를 구별하고, 언어 순서의 보통 인덱스를 앞부분 검색에 쓰지 못한다. */
	private static final Pattern EXPRESSION_INDEX_ONLY = LlmHints.pattern("^(?:LOWER|UPPER|TRIM|BTRIM|LEFT|SUBSTR|SUBSTRING|SPLIT_PART|MD5|LENGTH|REVERSE)\\s*\\(");

	private LlmUsageHints() {
	}

	static void add(String sql, Map<String, TableInfo> schema, List<TableUsage> usages, List<PlanRow> plan, Set<String> hints) {
		boolean postgres = LlmHints.isPostgres(schema);
		Pattern noSearch = postgres ? NO_POSTGRES_SEARCH : NO_INDEX_SEARCH;
		perTable(sql, schema, usages, plan, postgres, hints);
		orAcrossTables(sql, usages, hints);
		firstOfGroup(sql, hints);
		unsearchableWithOtherColumn(sql, schema, usages, noSearch, hints);
		if (postgres) {
			postgresOnly(sql, usages, plan, hints);
		}
		aggregatesTooMuch(usages, plan, hints);
		boolean filtered = usages.stream().anyMatch(usage -> usage.hasFilter() || !usage.wrapped.isEmpty());
		sortOrder(sql, schema, usages, filtered, hints);
		unfiltered(sql, schema, usages, plan, noSearch, filtered, hints);
	}

	private static void perTable(String sql, Map<String, TableInfo> schema, List<TableUsage> usages, List<PlanRow> plan, boolean postgres,
			Set<String> hints) {
		for (TableUsage usage : usages) {
			usage.wrapped.forEach((column, expressions) -> hints.add(postgres && EXPRESSION_INDEX_ONLY.matcher(expressions.iterator().next()).find()
					? "The expression %s hides column %s.%s from its index, and dropping or replacing the function changes which rows match. Only an index on the expression itself would help, which is not allowed here%s"
						.formatted(expressions.iterator().next(), usage.alias, column, usage.hasFilter() ? "; use the other conditions." : "; recommend caching.")
					: wrapped(usage, column, expressions)));
			usage.numberCompared.forEach((column, other) -> hints.add(
					"%s.%s is a string column but is compared with the number %s, so MySQL converts every %s and its index cannot be used. REWRITE: keep the same tables and columns and write the condition as %s.%s = %s. The CAST goes on the number, never on %s."
						.formatted(usage.alias, column, other.column(), column, usage.alias, column, other.converted(), column)));
			plan.stream().filter(row -> usage.alias.equalsIgnoreCase(row.table())).findFirst()
				.map(row -> Stream.of(conditions(sql, usage, schema.get(usage.table), row, usages.stream().noneMatch(TableUsage::hasFilter)), covering(sql, usage, schema.get(usage.table), row)))
				.ifPresent(found -> found.filter(Objects::nonNull).forEach(hints::add));
		}
	}

	private static void orAcrossTables(String sql, List<TableUsage> usages, Set<String> hints) {
		List<String> across = usages.stream().filter(usage -> usage.orAcrossTables).map(usage -> usage.alias).toList();
		if (!across.isEmpty()) {
			hints.add("The OR combines conditions on different tables (%s), so no index can narrow the join. REWRITE: one SELECT per side of the OR, each with the same select list but only its own condition, combined with UNION (not UNION ALL). Every SELECT keeps the whole clause %s, also where a joined table looks unused, because the join drops rows without a match."
				.formatted(String.join(", ", across), from(sql, across)));
		}
	}

	private static void firstOfGroup(String sql, Set<String> hints) {
		if (ROW_NUMBER.matcher(sql).find() && !LlmShapeHints.filtersPartition(sql)) {
			hints.add("ROW_NUMBER() sorts and numbers every row although only the first row of each group is kept. If the window is ordered by the unique id, REWRITE: join the table with (SELECT group_column, MAX(id) AS id ... GROUP BY group_column) on id, or MIN(id) for ascending order.");
		}
	}

	private static void unsearchableWithOtherColumn(String sql, Map<String, TableInfo> schema, List<TableUsage> usages, Pattern noSearch,
			Set<String> hints) {
		if (noSearch.matcher(sql).find() && !LlmShapeHints.hasGeneratedColumn(sql, schema)) {
			usages.stream().filter(usage -> !usage.equality.isEmpty() && !usage.isIndexed(schema.get(usage.table))).findFirst()
				.ifPresent(usage -> hints.add("An index cannot search the regular expression or the value inside the JSON document, and rewriting that condition does not change this. Keep the query as it is and add an index on %s (%s) only; the database checks the other condition on the few rows it finds."
					.formatted(usage.table, String.join(", ", usage.equality))));
		}
	}

	private static void postgresOnly(String sql, List<TableUsage> usages, List<PlanRow> plan, Set<String> hints) {
		usages.stream().filter(usage -> plan.stream().anyMatch(row -> usage.alias.equalsIgnoreCase(row.table()) && row.isFullTableScan()))
			.forEach(usage -> usage.range.stream().filter(column -> IndexDdl.isLiked(column, sql) && usage.equality.isEmpty()).findFirst()
				.ifPresent(column -> hints.add("%s LIKE 'abc%%' cannot use an ordinary index because of the language sort order, even if one on %s already exists. Keep the query as it is and answer CREATE INDEX on %s (%s) with that column alone; the pattern operator class is added automatically."
					.formatted(column, column, usage.table, column))));
		if (FENCE.matcher(sql).find()) {
			hints.add("OFFSET 0 skips no rows, but it stops the planner from using the outer condition inside the subquery. REWRITE: delete only the words OFFSET 0 and keep everything else; do not add a LIMIT or any condition.");
		}
	}

	private static void sortOrder(String sql, Map<String, TableInfo> schema, List<TableUsage> usages, boolean filtered, Set<String> hints) {
		String sameOrder = LlmTimeHints.sameOrder(SelectParser.parse(sql).select().getOrderByElements(), schema, usages);
		if (sameOrder != null) {
			hints.add(sameOrder);
		}
		else if (sortsByCalculation(sql) && !filtered) {
			hints.add("ORDER BY sorts by a value calculated from columns, and nothing filters the rows. An index stores columns, not that value, so every row must be read and sorted; recommend caching.");
		}
	}

	private static void unfiltered(String sql, Map<String, TableInfo> schema, List<TableUsage> usages, List<PlanRow> plan, Pattern noSearch,
			boolean filtered, Set<String> hints) {
		if (plan.size() == 1 && usages.size() == 1 && !filtered && readsLongText(sql, usages.getFirst(), schema)) {
			hints.add("The aggregate has no condition and needs the whole text column of every row, which an index cannot store; recommend caching.");
		}
		if (noSearch.matcher(sql).find() && !filtered && hints.stream().noneMatch(hint -> hint.contains(" LIKE '")) && !LlmShapeHints.hasGeneratedColumn(sql, schema)) {
			hints.add("The only condition is a regular expression or a value inside a JSON document. An ordinary index cannot search it, so every row must be read; recommend caching.");
		}
	}

	private static boolean readsLongText(String sql, TableUsage usage, Map<String, TableInfo> schema) {
		return AGGREGATES.matcher(sql).find() && usage.group.isEmpty() && usage.referenced != null && SelectParser.parse(sql).select() instanceof PlainSelect plain
				&& plain.getWhere() == null && usage.referenced.stream().anyMatch(column -> LONG_TEXTS.contains(schema.get(usage.table).columns().get(column)));
	}

	/** 이 테이블들을 조인하는 FROM 절. OR가 서브쿼리 안에 있어 바깥에서 찾지 못하면 말로 적는다. */
	private static String from(String sql, List<String> aliases) {
		if (SelectParser.parse(sql).select() instanceof PlainSelect select && select.getJoins() != null) {
			Set<String> joined = Stream.concat(Stream.of(select.getFromItem()), select.getJoins().stream().map(Join::getFromItem))
				.map(item -> item.getAlias() != null ? item.getAlias().getName() : item instanceof Table table ? table.getName() : "")
				.map(name -> name.replace("`", "").toLowerCase(Locale.ROOT))
				.collect(Collectors.toSet());
			if (aliases.stream().allMatch(alias -> joined.contains(alias.toLowerCase(Locale.ROOT)))) {
				return "FROM " + select.getFromItem() + select.getJoins().stream().map(join -> (join.isSimple() ? ", " : " ") + join).collect(Collectors.joining());
			}
		}
		return "FROM ... JOIN ... of the original query";
	}

	static boolean sortsByCalculation(String sql) {
		var order = SelectParser.parse(sql).select().getOrderByElements();
		return order != null && order.stream()
			.anyMatch(each -> !(each.getExpression() instanceof Column) && QueryShapeAnalyzer.containsColumn(each.getExpression()));
	}

	private static String wrapped(TableUsage usage, String column, Set<String> expressions) {
		String expression = expressions.iterator().next();
		if (SCATTERED.matcher(expression).find() || expressions.size() == 1 && POSTGRES_REPEATED.matcher(expression).find()) {
			return "The expression %s matches values scattered over the whole column %s.%s, so neither an index nor a rewrite can find them%s"
				.formatted(expression, usage.alias, column, usage.hasFilter() ? "; use the other conditions." : "; recommend caching.");
		}
		String hint = "The expression %s hides column %s.%s from its index, so do not add another index. REWRITE the condition: move the function or arithmetic to the constant side and compare the bare column with a constant or a range (>= start AND < end) that matches exactly the same rows."
			.formatted(String.join(" and ", expressions), usage.alias, column);
		if (expressions.size() > 1) {
			return hint + " Replace them together with one range on %s that meets all of them.".formatted(column);
		}
		if (NULL_DEFAULT.matcher(expression).find()) {
			Boolean matches = usage.nullMatches.get(column);
			return hint + (matches == null ? " Check whether rows where %s is NULL match through the default value; a bare comparison excludes them.".formatted(column)
					: matches ? " Rows where %s is NULL do match through the default value, so write (bare comparison OR %s IS NULL).".formatted(column, column)
							: " The default value does not meet the condition, so the expression is equivalent to the same comparison on the bare column %s alone; that comparison is the whole condition.".formatted(column));
		}
		if (DISTANCE.matcher(expression).find()) {
			return hint + " ABS is a range on both sides: ABS(col - c) <= n means col BETWEEN c - n AND c + n; ABS(DATEDIFF(col, D)) <= n means col >= D - INTERVAL n DAY AND col < D + INTERVAL 1 DAY + INTERVAL n DAY. Write D as the quoted date with INTERVAL and let MySQL calculate.";
		}
		if (DATE_DISTANCE.matcher(expression).find()) {
			return hint + " DATEDIFF counts calendar days and ignores the time. DATEDIFF(D, col) >= n means col < D + INTERVAL 1 DAY - INTERVAL n DAY, and DATEDIFF(D, col) <= n means col >= D - INTERVAL n DAY; DATEDIFF(col, D) >= n means col >= D + INTERVAL n DAY, and DATEDIFF(col, D) <= n means col < D + INTERVAL 1 DAY + INTERVAL n DAY. Write D as the quoted date with INTERVAL and let MySQL calculate; do not work out the dates yourself.";
		}
		if (INTERVAL.matcher(expression).find()) {
			return hint + " Write the constant with the opposite INTERVAL, like '2020-01-31' - INTERVAL 7 DAY instead of a date you worked out yourself.";
		}
		return PREFIX.matcher(expression).find() ? hint + " Comparing the first characters with 'abc' is the same as %s LIKE 'abc%%'.".formatted(column) : hint;
	}

	/** 테이블에 걸린 조건의 역할. 이미 그 컬럼을 모두 앞에 둔 인덱스가 있으면 null */
	private static String conditions(String sql, TableUsage usage, TableInfo table, PlanRow row, boolean alone) {
		if (row.rows() == null || row.rows() < FEW_ROWS && !row.isFullTableScan()) {
			return null;
		}
		Set<String> exact = new LinkedHashSet<>(usage.equality);
		exact.addAll(usage.listed);
		Set<String> range = new LinkedHashSet<>(usage.range);
		range.addAll(usage.truthy);
		range.removeAll(usage.listed);
		List<String> sort = usage.sort.stream().map(SortColumn::column).toList();
		Set<String> all = new LinkedHashSet<>(exact);
		Set<String> join = new LinkedHashSet<>(usage.join);
		join.addAll(usage.derivedJoin);
		all.addAll(join);
		all.addAll(range);
		all.addAll(sort);
		// 조건이 없으면 GROUP BY 인덱스는 테이블 전체를 읽는 것이라 여기서 다루지 않는다
		Set<String> group = exact.isEmpty() ? Set.of() : new LinkedHashSet<>(usage.group);
		all.addAll(group);
		if (all.size() < 2 && join.isEmpty() || table.indexes().stream()
			.anyMatch(index -> index.columns().size() >= all.size() && all.containsAll(index.columns().subList(0, all.size())))) {
			return null;
		}
		List<String> roles = new ArrayList<>();
		if (exact.isEmpty() && range.isEmpty() && !sort.isEmpty() && !join.isEmpty() && alone && LIMIT.matcher(sql).find()) {
			return "Nothing filters the rows and ORDER BY ... LIMIT needs only the first ones, so an index on %s with just the ORDER BY columns (%s) is read in order and stops early. Do not put the join column in it."
				.formatted(table.name(), usage.sort.stream().map(column -> column.column() + (column.descending() ? " DESC" : "")).collect(Collectors.joining(", ")));
		}
		if (all.size() == 1) {
			return "%s (%s) is only joined on %s in this query, and no index starts with it. Add an index on %s (%s); do not put columns of the other tables in it."
				.formatted(usage.alias, table.name(), join.iterator().next(), table.name(), join.iterator().next());
		}
		role(roles, "compared with = or IN", exact);
		role(roles, "joined to another table", join);
		role(roles, "range", range);
		role(roles, "GROUP BY", group);
		role(roles, "ORDER BY", usage.sort.stream().map(column -> column.column() + (column.descending() ? " DESC" : "")).toList());
		boolean mixed = usage.sort.stream().map(SortColumn::descending).distinct().count() > 1;
		return "Columns of %s (%s) in this query: %s. No existing index has them all. An index on %s should start with the = / IN / join columns and then have the range column or the %s columns."
			.formatted(usage.alias, table.name(), String.join("; ", roles), table.name(), group.isEmpty() ? "ORDER BY" : "GROUP BY")
				+ (mixed ? " ORDER BY mixes directions, so the index must list these columns exactly as %s; any other direction keeps the sort."
					.formatted(usage.sort.stream().map(each -> each.column() + (each.descending() ? " DESC" : " ASC")).collect(Collectors.joining(", "))) : "")
				+ (exact.isEmpty() && range.size() > 1 ? " Only the first range column narrows the search, so start with the one whose condition keeps the fewest rows (a condition near the end of the values, not one that most rows meet)." : "")
				+ (group.isEmpty() ? "" : " Put %s first and %s after it.".formatted(String.join(", ", exact), String.join(", ", group)));
	}

	/** 조건에 맞는 인덱스가 이미 있는데 집계하느라 많은 행을 읽는 테이블. 쓰는 컬럼을 모두 담으면 인덱스만 읽는다. */
	private static String covering(String sql, TableUsage usage, TableInfo table, PlanRow row) {
		Set<String> columns = new LinkedHashSet<>(usage.equality);
		columns.addAll(usage.range);
		if (columns.isEmpty() || !usage.join.isEmpty() || usage.referenced == null || !usage.isIndexed(table) || row.rows() == null || row.rows() < FEW_ROWS
				|| row.extraContains("Using index") && !row.extraContains("Using index condition") || !AGGREGATES.matcher(sql).find()) {
			return null;
		}
		columns.addAll(usage.group);
		columns.addAll(usage.referenced);
		return columns.size() > MAX_COVERING_COLUMNS || columns.size() < 2 ? null
				: "An index already starts with the filtered column of %s, so only avoiding the table rows helps: the query uses just %s. One index with all of these columns in this order, the filtered column first, answers the query from the index alone."
					.formatted(usage.alias, String.join(", ", columns));
	}

	private static void role(List<String> roles, String name, Iterable<String> columns) {
		String list = String.join(", ", columns);
		if (!list.isEmpty()) {
			roles.add(name + ": " + list);
		}
	}

	/** 묶은 결과의 몇 행만 쓰는데 테이블 전체를 묶는 파생 테이블 */
	private static void aggregatesTooMuch(List<TableUsage> usages, List<PlanRow> plan, Set<String> hints) {
		Set<String> grouped = usages.stream().filter(usage -> !usage.group.isEmpty() && !usage.hasFilter()).map(usage -> usage.alias)
			.collect(Collectors.toSet());
		boolean fewOuterRows = plan.stream().anyMatch(row -> "PRIMARY".equals(row.selectType()) && !row.isDerived() && row.rows() != null && row.rows() < FEW_ROWS);
		plan.stream()
			.filter(row -> "DERIVED".equals(row.selectType()) && grouped.contains(row.table()) && row.rows() != null && row.rows() >= FEW_ROWS && fewOuterRows)
			.findFirst()
			.ifPresent(row -> hints.add("The derived table or CTE groups all of %s (%d rows) although the outer query needs only a few groups. REWRITE without it: join %s directly to the filtered table and put the aggregates and GROUP BY in the outer query."
				.formatted(row.table(), row.rows(), row.table())));
	}

}
