package com.querysentinel.advisor;

import com.querysentinel.advisor.Suggestion.Type;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.SelectParser;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Optional;
import net.sf.jsqlparser.statement.select.Select;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.SelectItem;

/** SELECT 절에서 바깥 행마다 다시 도는 집계 서브쿼리를, 한 번에 집계해 조인하는 쿼리로 바꾼다. */
final class SubqueryRule {

	private static final Set<String> AGGREGATES = Set.of("count", "sum", "avg", "min", "max");

	/** 한 번에 집계하는 비용이 테이블을 한 번 읽는 것보다 커서, 반복해 읽는 행이 이만큼은 많아야 이득이다(샘플 DB 실측). */
	private static final int MIN_REPEATED_READS = 2;

	private SubqueryRule() {
	}

	static Optional<Draft> correlateAggregates(AdvisorInput input) {
		return correlated(SelectParser.parse(input.sql()).select(), input.schema())
			.map(rewritten -> new Draft("CORRELATE_AGGREGATE", Type.REWRITE, null, rewritten, null,
					"조인한 서브쿼리가 테이블 전체를 묶은 뒤에야 필요한 행을 고릅니다. 바깥 행이 적으면 행마다 그 행의 몫만 집계하는 편이 적게 읽습니다.",
					RowPrediction.describe(input, null), null));
	}

	/**
	 * {@code LEFT JOIN (SELECT k, 집계 .. GROUP BY k) x ON x.k = a.c}의 집계를 SELECT 절의 서브쿼리로 옮긴다. 키마다 한 행이라 행 수가 같고,
	 * 짝이 없으면 둘 다 NULL이다. COUNT만 서브쿼리에서 0이 되므로 {@code COALESCE(x.c, 0)}일 때만 옮긴다.
	 */
	static Optional<String> correlated(Select select, Map<String, TableInfo> schema) {
		if (!(select instanceof PlainSelect plain) || plain.getJoins() == null || plain.getWhere() == null || plain.getGroupBy() != null || plain.getHaving() != null
				|| plain.getDistinct() != null || plain.getWithItemsList() != null || !(plain.getFromItem() instanceof Table from)) {
			return Optional.empty();
		}
		TableInfo outer = schema.get(QueryShapeAnalyzer.clean(from.getName()));
		String driving = QueryShapeAnalyzer.clean(from.getAlias() == null ? from.getName() : from.getAlias().getName());
		if (outer == null || plain.getJoins().size() != 1) {
			return Optional.empty();
		}
		Join join = plain.getJoins().getFirst();
		if (!join.isLeft() || join.getOnExpressions().size() != 1 || !(join.getOnExpressions().iterator().next() instanceof EqualsTo on)
				|| !(join.getFromItem() instanceof ParenthesedSelect derived) || derived.getAlias() == null || !(derived.getSelect() instanceof PlainSelect inner)
				|| !(inner.getFromItem() instanceof Table table) || inner.getJoins() != null || inner.getHaving() != null || inner.getDistinct() != null
				|| inner.getLimit() != null || inner.getOffset() != null || inner.getFetch() != null || inner.getOrderByElements() != null
				|| inner.getWithItemsList() != null || inner.getGroupBy() == null || inner.getGroupBy().getGroupByExpressionList().size() != 1
				|| !(inner.getGroupBy().getGroupByExpressionList().get(0) instanceof Column key)) {
			return Optional.empty();
		}
		TableInfo grouped = schema.get(QueryShapeAnalyzer.clean(table.getName()));
		String name = QueryShapeAnalyzer.clean(derived.getAlias().getName());
		// 집계 결과의 이름 → 집계 함수
		Map<String, Function> aggregates = new LinkedHashMap<>();
		String keyName = null;
		for (SelectItem<?> item : inner.getSelectItems()) {
			String output = item.getAlias() == null ? null : QueryShapeAnalyzer.clean(item.getAlias().getName());
			if (item.getExpression().toString().equals(key.toString())) {
				keyName = output == null ? QueryShapeAnalyzer.clean(key.getColumnName()) : output;
			}
			else if (output != null && item.getExpression() instanceof Function function && AGGREGATES.contains(function.getName().toLowerCase(Locale.ROOT))) {
				aggregates.put(output, function);
			}
			else {
				return Optional.empty();
			}
		}
		Column joined = on.getLeftExpression() instanceof Column left && isFrom(left, name) ? left
				: on.getRightExpression() instanceof Column right && isFrom(right, name) ? right : null;
		Expression other = joined == on.getLeftExpression() ? on.getRightExpression() : on.getLeftExpression();
		if (grouped == null || keyName == null || joined == null || !keyName.equals(QueryShapeAnalyzer.clean(joined.getColumnName()))
				|| !(other instanceof Column link) || !isFrom(link, driving)
				|| !isInteger(grouped, key) || !isInteger(outer, link)) {
			return Optional.empty();
		}
		String inside = table.getAlias() == null ? table.getName() : table.getAlias().getName();
		// 안팎이 같은 이름이면 바깥 컬럼을 가리킬 수 없다
		if (QueryShapeAnalyzer.clean(inside).equals(driving)) {
			return Optional.empty();
		}
		String where = " WHERE " + (inner.getWhere() == null ? "" : "(" + inner.getWhere() + ") AND ") + inside + "." + key.getColumnName() + " = " + link + ")";
		List<String> items = new ArrayList<>();
		for (SelectItem<?> item : plain.getSelectItems()) {
			Column used = item.getExpression() instanceof Column column && isFrom(column, name) ? column : null;
			Expression fallback = null;
			if (item.getExpression() instanceof Function coalesce && coalesce.getName().equalsIgnoreCase("COALESCE") && coalesce.getParameters() != null
					&& coalesce.getParameters().size() == 2 && coalesce.getParameters().get(0) instanceof Column column && isFrom(column, name)
					&& Condition.number((Expression) coalesce.getParameters().get(1)) != null) {
				used = column;
				fallback = (Expression) coalesce.getParameters().get(1);
			}
			if (used == null) {
				if (mentions(item.toString(), name) || item.getExpression() instanceof AllColumns) {
					return Optional.empty();
				}
				items.add(item.toString());
				continue;
			}
			Function aggregate = aggregates.get(QueryShapeAnalyzer.clean(used.getColumnName()));
			boolean count = aggregate != null && aggregate.getName().equalsIgnoreCase("count");
			if (aggregate == null || count && !(fallback != null && Long.valueOf(0).equals(Condition.number(fallback)))) {
				return Optional.empty();
			}
			String subquery = "(SELECT " + aggregate + " FROM " + table + where;
			String value = fallback == null || count ? subquery : "COALESCE(" + subquery + ", " + fallback + ")";
			items.add(value + (item.getAlias() == null ? " AS " + used.getColumnName() : item.getAlias().toString()));
		}
		String rest = " WHERE " + plain.getWhere() + (plain.getOrderByElements() == null ? ""
				: " ORDER BY " + plain.getOrderByElements().stream().map(Object::toString).collect(Collectors.joining(", ")))
				+ (plain.getLimit() == null ? "" : plain.getLimit().toString()) + (plain.getOffset() == null ? "" : plain.getOffset().toString());
		return mentions(rest, name) || plain.getFetch() != null ? Optional.empty()
				: Optional.of("SELECT " + String.join(", ", items) + " FROM " + from + rest);
	}

	private static boolean isFrom(Column column, String alias) {
		return column.getTable() != null && column.getTable().getName() != null && QueryShapeAnalyzer.clean(column.getTable().getName()).equals(alias);
	}

	private static boolean isInteger(TableInfo table, Column column) {
		return table.columns().getOrDefault(QueryShapeAnalyzer.clean(column.getColumnName()), "").endsWith("int");
	}

	private static boolean mentions(String sql, String alias) {
		return sql.toLowerCase(Locale.ROOT).matches("(?s).*(?<![\\w.])[`\"]?" + java.util.regex.Pattern.quote(alias) + "[`\"]?\\..*");
	}

	/** 바깥이 LIMIT으로 몇 행만 읽으면 지금 방식이 더 빠르므로 바꾸지 않는다. */
	static Optional<Draft> joinAggregates(AdvisorInput input) {
		boolean dependent = input.current().getPlan().stream().anyMatch(row -> "DEPENDENT SUBQUERY".equals(row.selectType()));
		if (!dependent || !(SelectParser.parse(input.sql()).select() instanceof PlainSelect select)
				|| select.getLimit() != null || select.getGroupBy() != null || select.getDistinct() != null
				|| select.getHaving() != null) {
			return Optional.empty();
		}
		List<String> items = new ArrayList<>();
		List<String> joins = new ArrayList<>();
		for (SelectItem<?> item : select.getSelectItems()) {
			if (item.getExpression() instanceof AllColumns || item.getExpression() instanceof Function) {
				return Optional.empty();
			}
			Correlated correlated = item.getExpression() instanceof ParenthesedSelect subquery
					&& subquery.getSelect() instanceof PlainSelect inner ? Correlated.of(inner, input) : null;
			if (correlated == null || !readsRepeatedly(input, correlated.table())) {
				items.add(item.toString());
				continue;
			}
			String name = "qs_agg" + (joins.size() + 1);
			joins.add(correlated.join(name));
			items.add(correlated.value(name) + (item.getAlias() == null ? "" : item.getAlias().toString()));
		}
		if (joins.isEmpty()) {
			return Optional.empty();
		}
		String outerJoins = select.getJoins() == null ? ""
				: select.getJoins().stream().map(join -> (join.isSimple() ? ", " : " ") + join).collect(Collectors.joining());
		if (outerJoins.startsWith(",") || outerJoins.contains(" , ")) {
			return Optional.empty();
		}
		String rewritten = "SELECT " + String.join(", ", items) + " FROM " + select.getFromItem() + outerJoins + " "
				+ String.join(" ", joins) + (select.getWhere() == null ? "" : " WHERE " + select.getWhere())
				+ (select.getOrderByElements() == null ? ""
						: " ORDER BY " + select.getOrderByElements().stream().map(Object::toString).collect(Collectors.joining(", ")));
		String rationale = String.format(Locale.ROOT,
				"SELECT 절의 서브쿼리 %d개가 바깥 행마다 다시 실행됩니다(DEPENDENT SUBQUERY). 먼저 한 번에 집계한 뒤 조인하면 반복이 없어집니다. 짝이 없는 행도 그대로 남도록 LEFT JOIN을 씁니다.",
				joins.size());
		return Optional.of(new Draft("JOIN_SUBQUERY", Type.REWRITE, null, rewritten, null, rationale,
				RowPrediction.describe(input, null), null));
	}

	/** 바깥 행마다 읽는 행을 모두 더하면 테이블을 여러 번 읽는 셈인지. 몇 행만 보는 바깥 쿼리면 지금 방식이 빠르다. */
	private static boolean readsRepeatedly(AdvisorInput input, Table table) {
		List<PlanRow> plan = input.current().getPlan();
		String alias = QueryShapeAnalyzer.clean(table.getAlias() == null ? table.getName() : table.getAlias().getName());
		long outer = plan.stream().filter(row -> !row.selectType().contains("SUBQUERY") && row.rows() != null).mapToLong(PlanRow::rows).max().orElse(1);
		long each = plan.stream()
			.filter(row -> "DEPENDENT SUBQUERY".equals(row.selectType()) && alias.equalsIgnoreCase(row.table()) && row.rows() != null)
			.mapToLong(PlanRow::rows)
			.max()
			.orElse(0);
		return outer * each >= MIN_REPEATED_READS * input.schema().get(QueryShapeAnalyzer.clean(table.getName())).estimatedRows();
	}

	/** {@code SELECT 집계(..) FROM 테이블 WHERE 테이블.키 = 바깥.컬럼 AND 테이블만 쓰는 조건} 꼴의 서브쿼리 */
	private record Correlated(Table table, Column key, String outer, Function aggregate, List<String> filters) {

		static Correlated of(PlainSelect inner, AdvisorInput input) {
			if (!(inner.getFromItem() instanceof Table table) || inner.getJoins() != null || inner.getGroupBy() != null
					|| inner.getHaving() != null || inner.getLimit() != null || inner.getOrderByElements() != null
					|| inner.getSelectItems().size() != 1
					|| !(inner.getSelectItems().getFirst().getExpression() instanceof Function aggregate)
					|| !AGGREGATES.contains(aggregate.getName().toLowerCase(Locale.ROOT))) {
				return null;
			}
			TableInfo info = input.schema().get(QueryShapeAnalyzer.clean(table.getName()));
			if (info == null || !usesOnly(aggregate, table, info)) {
				return null;
			}
			List<Expression> conditions = new ArrayList<>();
			for (Expression rest = inner.getWhere(); rest != null;) {
				boolean more = rest instanceof AndExpression;
				conditions.add(more ? ((AndExpression) rest).getRightExpression() : rest);
				rest = more ? ((AndExpression) rest).getLeftExpression() : null;
			}
			Column key = null;
			String outer = null;
			List<String> filters = new ArrayList<>();
			for (Expression condition : conditions.reversed()) {
				if (usesOnly(condition, table, info)) {
					filters.add(condition.toString());
				}
				else if (key == null && condition instanceof EqualsTo equals && equals.getLeftExpression() instanceof Column left
						&& equals.getRightExpression() instanceof Column right
						&& belongs(left, table, info) != belongs(right, table, info)) {
					key = belongs(left, table, info) ? left : right;
					outer = (key == left ? right : left).toString();
				}
				else {
					return null;
				}
			}
			return key == null ? null : new Correlated(table, key, outer, aggregate, filters);
		}

		/** 이름이 바깥 컬럼과 겹치지 않도록 qs_ 접두어를 쓴다. */
		String join(String name) {
			return "LEFT JOIN (SELECT " + key + " AS qs_key, " + aggregate + " AS qs_value FROM " + table
					+ (filters.isEmpty() ? "" : " WHERE " + String.join(" AND ", filters)) + " GROUP BY " + key + ") AS " + name
					+ " ON " + name + ".qs_key = " + outer;
		}

		/** COUNT만 짝이 없을 때 NULL이 아니라 0이다. */
		String value(String name) {
			return "count".equalsIgnoreCase(aggregate.getName()) ? "COALESCE(" + name + ".qs_value, 0)" : name + ".qs_value";
		}

		private static boolean belongs(Column column, Table table, TableInfo info) {
			String qualifier = column.getTable() == null || column.getTable().getName() == null ? null
					: QueryShapeAnalyzer.clean(column.getTable().getName());
			String alias = QueryShapeAnalyzer.clean(table.getAlias() == null ? table.getName() : table.getAlias().getName());
			return qualifier == null ? info.columns().containsKey(QueryShapeAnalyzer.clean(column.getColumnName()))
					: qualifier.equals(alias);
		}

		private static boolean usesOnly(Expression expression, Table table, TableInfo info) {
			boolean[] only = { true };
			expression.accept(new ExpressionVisitorAdapter<Void>() {
				@Override
				public <S> Void visit(Column column, S context) {
					only[0] &= belongs(column, table, info);
					return null;
				}

				@Override
				public <S> Void visit(ParenthesedSelect select, S context) {
					only[0] = false;
					return null;
				}
			}, null);
			return only[0];
		}

	}

}
