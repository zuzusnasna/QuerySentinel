package com.querysentinel.advisor;

import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.SelectParser;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.sf.jsqlparser.expression.AnalyticExpression;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.MinorThanEquals;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.UnionOp;

/** 쿼리의 짜임새(행 비교, 개수로 존재 확인, UNION 뒤의 정렬, 윈도 밖의 조건)로 만드는 힌트 */
final class LlmShapeHints {

	private static final int BIG_OFFSET = 10_000;

	private static final Set<String> EXISTS = Set.of("> 0", ">= 1", "<> 0", "!= 0");

	private static final Set<String> NOT_EXISTS = Set.of("= 0", "< 1", "<= 0");

	private static final Set<String> ROW_ORDER = Set.of("<", "<=", ">", ">=");

	/** 그룹 1, 2는 JSON 컬럼과 경로 */
	private static final List<Pattern> JSON_VALUES = List.of(
			Pattern.compile("(\\w+)`?\\s*->>\\s*'([^']+)'"),
			Pattern.compile("JSON_UNQUOTE\\(\\s*JSON_EXTRACT\\(\\s*(?:`?\\w+`?\\.)?`?(\\w+)`?\\s*,\\s*(?:_\\w+)?\\\\?'([^'\\\\]+)", Pattern.CASE_INSENSITIVE));

	private LlmShapeHints() {
	}

	static void add(String sql, Map<String, TableInfo> schema, Set<String> hints) {
		Select select = SelectParser.parse(sql).select();
		sortedUnion(select, hints);
		if (select instanceof PlainSelect plain) {
			conditions(plain.getWhere(), hints);
			LlmExactHints.add(plain.getWhere(), hints);
			if (LlmHints.isPostgres(schema)) {
				LlmPostgresHints.add(plain.getWhere(), schema, hints);
			}
			partitionFilter(plain, hints);
			firstRows(plain, hints);
		}
		schema.values().forEach(table -> table.generated().forEach((column, expression) -> {
			if (jsonValues(sql).stream().anyMatch(jsonValues(expression)::contains)) {
				hints.add("The JSON value in the condition is already stored in the generated column %s.%s, and MySQL uses an index on that column for this expression. Keep the query as it is and add an index on %s (%s)."
					.formatted(table.name(), column, table.name(), column));
			}
		}));
	}

	/** 정렬할 인덱스가 있는데 큰 OFFSET만큼 넓은 행을 읽는 쿼리. 키만 먼저 고르면 버릴 행은 인덱스에서만 읽는다. 정렬이 기본 키뿐이면 null */
	static String deferredJoin(String sql, Map<String, TableInfo> schema) {
		if (!(SelectParser.parse(sql).select() instanceof PlainSelect plain) || plain.getJoins() != null || plain.getGroupBy() != null
				|| plain.getDistinct() != null || !(plain.getFromItem() instanceof Table from) || plain.getOrderByElements() == null
				|| plain.getOffset() == null || !(plain.getOffset().getOffset() instanceof LongValue skipped) || skipped.getValue() < BIG_OFFSET
				|| !(plain.getOrderByElements().getFirst().getExpression() instanceof Column sort)) {
			return null;
		}
		TableInfo table = schema.get(from.getName().replace("`", ""));
		String first = sort.getColumnName().replace("`", "").toLowerCase(Locale.ROOT);
		List<String> key = table == null ? List.of() : table.indexes().stream().filter(index -> "PRIMARY".equals(index.name()))
			.findFirst().map(IndexInfo::columns).orElse(List.of());
		if (key.size() != 1 || key.contains(first) || table.indexes().stream().noneMatch(index -> index.columns().getFirst().startsWith(first))) {
			return null;
		}
		String alias = from.getAlias() == null ? from.getName() : from.getAlias().getName();
		String page = plain.toString().replaceFirst(Pattern.quote(plain.getSelectItems().stream().map(Object::toString).collect(Collectors.joining(", "))),
				Matcher.quoteReplacement(alias + "." + key.getFirst()));
		return "The large OFFSET reads whole rows only to discard them, although an index already has the sort order. REWRITE as a deferred join that picks the keys first: SELECT the same columns, each with its table name, FROM %s JOIN (%s) page ON page.%s = %s.%s, then repeat the original ORDER BY with table names. Do not repeat LIMIT or OFFSET outside, and do not add a WHERE condition or a new index."
			.formatted(from, page, key.getFirst(), alias, key.getFirst());
	}

	/** 조건의 JSON 값이 생성 컬럼에 있으면 인덱스로 찾을 수 있다. */
	static boolean hasGeneratedColumn(String sql, Map<String, TableInfo> schema) {
		return schema.values().stream().flatMap(table -> table.generated().values().stream())
			.anyMatch(expression -> jsonValues(sql).stream().anyMatch(jsonValues(expression)::contains));
	}

	private static Set<String> jsonValues(String text) {
		return JSON_VALUES.stream().flatMap(pattern -> pattern.matcher(text).results())
			.map(match -> match.group(1).toLowerCase(Locale.ROOT) + " " + match.group(2)).collect(Collectors.toSet());
	}

	private static void conditions(Expression where, Set<String> hints) {
		if (where instanceof AndExpression and) {
			conditions(and.getLeftExpression(), hints);
			conditions(and.getRightExpression(), hints);
		}
		else if (where instanceof ParenthesedExpressionList<?> group && group.size() == 1) {
			conditions(group.get(0), hints);
		}
		else if (where instanceof BinaryExpression comparison) {
			countForExistence(comparison, hints);
			rowOrder(comparison, hints);
		}
	}

	private static void countForExistence(BinaryExpression comparison, Set<String> hints) {
		if (!(comparison.getLeftExpression() instanceof ParenthesedSelect subquery) || !(subquery.getSelect() instanceof PlainSelect inner)
				|| inner.getGroupBy() != null || inner.getSelectItems().size() != 1 || !(comparison.getRightExpression() instanceof LongValue number)
				|| !(inner.getSelectItem(0).getExpression() instanceof Function count) || !"COUNT".equalsIgnoreCase(count.getName())) {
			return;
		}
		String test = comparison.getStringExpression() + " " + number.getValue();
		if (EXISTS.contains(test) || NOT_EXISTS.contains(test)) {
			hints.add("The subquery counts every matching row only to learn whether one exists. REWRITE: replace the whole comparison with %s and keep everything else. EXISTS stops at the first match; do not use a JOIN, which repeats rows."
				.formatted((EXISTS.contains(test) ? "" : "NOT ") + "EXISTS " + subquery.toString()
					.replaceFirst(Pattern.quote(inner.getSelectItem(0).toString()), Matcher.quoteReplacement("1"))));
		}
	}

	/** (a, b) &lt; (x, y)는 인덱스로 찾지 못하므로 풀어 쓴 조건을 알려 준다. */
	private static void rowOrder(BinaryExpression comparison, Set<String> hints) {
		String operator = comparison.getStringExpression();
		if (ROW_ORDER.contains(operator) && comparison.getLeftExpression() instanceof ParenthesedExpressionList<?> left && left.size() > 1
				&& comparison.getRightExpression() instanceof ParenthesedExpressionList<?> right && right.size() == left.size()) {
			String strict = operator.substring(0, 1);
			int last = left.size() - 1;
			String expanded = left.get(last) + " " + operator + " " + right.get(last);
			for (int i = last - 1; i >= 0; i--) {
				expanded = "(%s %s %s OR (%s = %s AND %s))".formatted(left.get(i), strict, right.get(i), left.get(i), right.get(i), expanded);
			}
			hints.add("MySQL cannot search an index with the row comparison %s. REWRITE it as %s %s= %s AND %s and keep everything else; comparing each column separately with AND would lose rows."
				.formatted(comparison, left.get(0), strict, right.get(0), expanded));
		}
	}

	private static void sortedUnion(Select select, Set<String> hints) {
		Select union = select;
		if (select instanceof PlainSelect plain && plain.getWhere() == null && plain.getJoins() == null && plain.getGroupBy() == null
				&& plain.getFromItem() instanceof ParenthesedSelect derived) {
			union = derived.getSelect();
		}
		Limit limit = select.getLimit();
		if (union instanceof SetOperationList list && select.getOrderByElements() != null && limit != null
				&& limit.getRowCount() instanceof LongValue count && list.getSelects().stream().allMatch(each -> each.getLimit() == null)
				&& list.getOperations().stream().allMatch(each -> each instanceof UnionOp op && op.isAll())) {
			long skipped = select.getOffset() != null && select.getOffset().getOffset() instanceof LongValue offset ? offset.getValue()
					: limit.getOffset() instanceof LongValue offset ? offset.getValue() : 0;
			hints.add("Every branch of the UNION ALL is read completely before the outer ORDER BY ... LIMIT keeps a few rows. REWRITE: wrap each branch in its own parentheses and end it with its own ORDER BY (the column of that table) and LIMIT %d, and keep the outer ORDER BY and LIMIT: (SELECT ... ORDER BY ... LIMIT %d) UNION ALL (SELECT ... ORDER BY ... LIMIT %d) ORDER BY ... LIMIT ... Do not add any WHERE condition."
				.formatted(count.getValue() + skipped, count.getValue() + skipped, count.getValue() + skipped));
		}
	}

	/** 파생 테이블 밖에서 PARTITION BY 컬럼을 거르면 MySQL이 안쪽에서 먼저 거른다. */
	private static void partitionFilter(PlainSelect select, Set<String> hints) {
		if (select.getFromItem() instanceof ParenthesedSelect derived && derived.getSelect() instanceof PlainSelect inner
				&& inner.getJoins() == null && inner.getFromItem() instanceof Table table) {
			inner.getSelectItems().stream().map(item -> item.getExpression()).filter(AnalyticExpression.class::isInstance)
				.map(AnalyticExpression.class::cast).filter(window -> window.getPartitionExpressionList() != null).findFirst()
				.ifPresent(window -> window.getPartitionExpressionList().stream()
					.filter(each -> each instanceof Column column && isFiltered(select.getWhere(), column.getColumnName())).findFirst()
					.ifPresent(each -> {
						String sort = window.getOrderByElements() == null ? ""
								: window.getOrderByElements().stream().map(element -> element.getExpression().toString().replaceAll("^\\w+\\.", "")).collect(Collectors.joining(", "));
						hints.add("The outer condition on %s is applied before the window function, because it is the PARTITION BY column. An index on %s that starts with %s and then has the ORDER BY columns of the window (%s) reads only those rows; the query can stay as it is."
							.formatted(((Column) each).getColumnName(), table.getName(), ((Column) each).getColumnName(), sort));
					}));
		}
	}

	/** 전체에 매긴 순번이 n 이하인 행은 같은 순서로 정렬한 앞의 n행이다. */
	private static void firstRows(PlainSelect select, Set<String> hints) {
		if (select.getJoins() != null || !(select.getFromItem() instanceof ParenthesedSelect derived) || !(derived.getSelect() instanceof PlainSelect inner)
				|| inner.getGroupBy() != null || inner.getDistinct() != null || inner.getLimit() != null
				|| !(select.getWhere() instanceof MinorThanEquals limit) || !(limit.getLeftExpression() instanceof Column number)
				|| !(limit.getRightExpression() instanceof LongValue count)) {
			return;
		}
		inner.getSelectItems().stream()
			.filter(item -> item.getAlias() != null && item.getAlias().getName().equalsIgnoreCase(number.getColumnName()))
			.map(item -> item.getExpression()).filter(AnalyticExpression.class::isInstance).map(AnalyticExpression.class::cast)
			.filter(window -> "ROW_NUMBER".equalsIgnoreCase(window.getName()) && window.getOrderByElements() != null
					&& (window.getPartitionExpressionList() == null || window.getPartitionExpressionList().isEmpty()))
			.findFirst()
			.ifPresent(window -> {
				String rest = inner.toString().substring(inner.toString().indexOf(" FROM ", inner.toString().indexOf(window.toString()) + window.toString().length()) + 1);
				hints.add("The window numbers and sorts every row only to keep the first %d. REWRITE without the derived table and without ROW_NUMBER(): SELECT the same output columns, then exactly %s ORDER BY %s LIMIT %d"
					.formatted(count.getValue(), rest, window.getOrderByElements().stream().map(Object::toString).collect(Collectors.joining(", ")), count.getValue()));
			});
	}

	static boolean filtersPartition(String sql) {
		Set<String> hints = new HashSet<>();
		if (SelectParser.parse(sql).select() instanceof PlainSelect plain) {
			partitionFilter(plain, hints);
		}
		return !hints.isEmpty();
	}

	private static boolean isFiltered(Expression where, String column) {
		return where instanceof AndExpression and ? isFiltered(and.getLeftExpression(), column) || isFiltered(and.getRightExpression(), column)
				: where instanceof EqualsTo equals && equals.getLeftExpression() instanceof Column left && left.getColumnName().equalsIgnoreCase(column)
						&& !QueryShapeAnalyzer.containsColumn(equals.getRightExpression());
	}

}
