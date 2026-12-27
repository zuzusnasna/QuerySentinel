package com.querysentinel.advisor;

import com.querysentinel.advisor.Suggestion.Type;
import com.querysentinel.measure.TableInfo;
import com.querysentinel.query.SelectParser;
import java.util.Locale;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.CaseExpression;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.sf.jsqlparser.expression.AnalyticExpression;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.operators.arithmetic.Addition;
import net.sf.jsqlparser.expression.operators.arithmetic.Subtraction;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.UnionOp;
import net.sf.jsqlparser.statement.select.WithItem;

/** 결과는 같은데 일을 더 하게 만드는 쿼리 구조를 줄인다. */
final class StructureRule {

	/** 컬럼과 상수만 남겨도 그룹마다 값이 하나뿐인 식 */
	private static final Set<String> AGGREGATES = Set.of("count", "sum", "avg", "min", "max", "group_concat", "string_agg", "array_agg", "json_arrayagg", "json_objectagg",
			"json_agg", "jsonb_agg", "bit_and", "bit_or", "bit_xor", "bool_and", "bool_or", "every", "std", "stddev", "stddev_pop", "stddev_samp", "variance", "var_pop", "var_samp",
			"any_value", "grouping", "rand", "random", "uuid");

	private StructureRule() {
	}

	static Optional<Draft> simplify(AdvisorInput input) {
		Select select = SelectParser.parse(input.sql()).select();
		List<String> changes = simplify(select, input.schema());
		// 구조를 바꾼 자리(WHERE로 옮긴 조건, 조인을 뺀 쿼리)의 조건도 함께 풀어야 인덱스를 쓴다
		if (!changes.isEmpty()) {
			changes.addAll(RewriteRule.unwrap(select, input.schema()));
		}
		return changes.isEmpty() ? Optional.empty()
				: Optional.of(new Draft("SIMPLIFY_QUERY", Type.REWRITE, null, select.toString(), null, String.join(" ", changes), RowPrediction.describe(input, null), null));
	}

	/**
	 * {@code SELECT SUM(CASE WHEN c THEN x ELSE 0 END) FROM t}: 모든 집계가 같은 조건 c를 쓰면 c를 WHERE로 옮긴다.
	 * ELSE 0인 합계는 c인 행이 없어도 다른 행이 있으면 0이므로, 그 경우를 서브쿼리로 남겨 값이 같다.
	 */
	private static void conditionalAggregates(PlainSelect select, List<String> changes) {
		if (!(select.getFromItem() instanceof Table table) || select.getJoins() != null || select.getGroupBy() != null || select.getHaving() != null
				|| select.getDistinct() != null || select.getLimit() != null || select.getOffset() != null || select.getWithItemsList() != null) {
			return;
		}
		Expression shared = null;
		List<CaseExpression> cases = new ArrayList<>();
		for (SelectItem<?> item : select.getSelectItems()) {
			if (!(item.getExpression() instanceof Function function) || !function.getName().toUpperCase(Locale.ROOT).matches("SUM|COUNT|MIN|MAX")
					|| function.isDistinct() || function.getKeep() != null || function.getParameters() == null || function.getParameters().size() != 1
					|| !(function.getParameters().get(0) instanceof CaseExpression each) || each.getSwitchExpression() != null || each.getWhenClauses().size() != 1) {
				return;
			}
			Expression when = each.getWhenClauses().getFirst().getWhenExpression();
			Expression otherwise = each.getElseExpression();
			boolean zero = otherwise instanceof LongValue value && value.getValue() == 0 && function.getName().equalsIgnoreCase("SUM");
			if (shared != null && !shared.toString().equals(when.toString()) || otherwise != null && !(otherwise instanceof NullValue) && !zero) {
				return;
			}
			shared = when;
			cases.add(each);
		}
		if (shared == null || shared.toString().matches("(?is).*\\b(SELECT|RAND|RANDOM|SYSDATE|UUID)\\b.*")) {
			return;
		}
		String where = select.getWhere() == null ? null : "(" + select.getWhere() + ")";
		String unmatched = "(SELECT 0 FROM " + table + " WHERE " + (where == null ? "" : where + " AND ") + "(" + shared + ") IS NOT TRUE LIMIT 1)";
		List<String> items = new ArrayList<>();
		for (int i = 0; i < cases.size(); i++) {
			SelectItem<?> item = select.getSelectItems().get(i);
			Function function = (Function) item.getExpression();
			String value = function.getName() + "(" + cases.get(i).getWhenClauses().getFirst().getThenExpression() + ")";
			boolean zero = cases.get(i).getElseExpression() instanceof LongValue;
			items.add((zero ? "COALESCE(" + value + ", " + unmatched + ")" : value) + (item.getAlias() == null ? "" : item.getAlias().toString()));
		}
		PlainSelect moved = (PlainSelect) SelectParser.parse("SELECT " + String.join(", ", items) + " FROM " + table + " WHERE "
				+ (where == null ? "" : where + " AND ") + "(" + shared + ")").select();
		select.setSelectItems(moved.getSelectItems());
		select.setWhere(moved.getWhere());
		changes.add("모든 집계가 `" + shared + "`인 행만 세므로 조건을 WHERE로 옮겨 그 행만 읽습니다.");
	}

	/** select를 직접 바꾸고, 바꾼 내용을 돌려준다. */
	static List<String> simplify(Select select, Map<String, TableInfo> given) {
		Map<String, TableInfo> schema = ConditionScan.trusted(select, given);
		boolean postgres = schema.values().stream().anyMatch(table -> !table.clustered());
		List<String> changes = new ArrayList<>();
		if (select instanceof PlainSelect outer) {
			filterInside(outer, schema, changes);
			conditionalAggregates(outer, changes);
		}
		for (PlainSelect each : ConditionScan.of(select).selects) {
			filterBeforeGrouping(each, schema, changes);
			filterBeforeNumbering(each, schema, changes);
			distinctKey(each, schema, changes);
			countedKey(each, schema, changes);
			sortedByPlainColumn(each, schema, changes);
			unusedJoin(each, schema, postgres, changes);
			sortedBeforeCounting(each, changes);
			emptyOffset(each, postgres, changes);
		}
		RelationRule.apply(select, schema, changes);
		materialized(select, postgres, changes);
		limitedUnion(select, changes);
		return changes;
	}

	/** {@code GROUP BY a HAVING a = 1}: 묶는 컬럼의 조건은 묶기 전에 걸어도 결과가 같다. */
	private static void filterBeforeGrouping(PlainSelect select, Map<String, TableInfo> schema, List<String> changes) {
		havingWithoutGroups(select, changes);
		if (select.getHaving() == null || select.getGroupBy() == null || select.getGroupBy().toString().toUpperCase().matches("(?s).*(ROLLUP|CUBE|GROUPING SETS).*")) {
			return;
		}
		Set<String> keys = select.getGroupBy().getGroupByExpressionList() == null ? Set.of()
				: ((List<?>) select.getGroupBy().getGroupByExpressionList()).stream().filter(Column.class::isInstance).map(Object::toString).collect(Collectors.toSet());
		// SELECT의 별칭이 컬럼 이름을 가리면 무엇을 거르는지 알 수 없다
		Set<String> aliases = select.getSelectItems().stream().filter(item -> item.getAlias() != null && !item.getExpression().toString().equals(item.getAlias().getName()))
			.map(item -> QueryShapeAnalyzer.clean(item.getAlias().getName())).collect(Collectors.toSet());
		List<Expression> moved = new ArrayList<>();
		List<Expression> kept = new ArrayList<>();
		for (Expression each : OrRule.split(select.getHaving(), false)) {
			List<Column> columns = columns(each);
			boolean usable = !columns.isEmpty() && columns.stream().allMatch(column -> keys.contains(column.toString()) && !aliases.contains(QueryShapeAnalyzer.clean(column.getColumnName())))
					&& !each.toString().toUpperCase().contains("SELECT") && functions(each).stream().noneMatch(AGGREGATES::contains);
			(usable || comparesKey(select, each, schema, aliases) ? moved : kept).add(each);
		}
		if (moved.isEmpty()) {
			return;
		}
		select.setWhere(Stream.concat(select.getWhere() == null ? Stream.empty() : Stream.of(select.getWhere()), moved.stream()).map(StructureRule::grouped).reduce(AndExpression::new).orElseThrow());
		select.setHaving(kept.stream().map(StructureRule::grouped).reduce(AndExpression::new).orElse(null));
		changes.add("묶는 컬럼에 건 HAVING 조건 `" + moved.stream().map(Object::toString).collect(Collectors.joining(" AND ")) + "`를 WHERE로 옮겨, 묶기 전에 행을 거릅니다.");
	}

	/** {@code GROUP BY DATE(t) HAVING DATE(t) >= x}: 묶는 식을 고정된 값과 비교하는 조건 */
	private static boolean comparesKey(PlainSelect select, Expression condition, Map<String, TableInfo> schema, Set<String> aliases) {
		TableInfo table = onlyTable(select, schema);
		if (table == null || select.getGroupBy().getGroupByExpressionList() == null) {
			return false;
		}
		String text = condition.toString();
		for (Object key : (List<?>) select.getGroupBy().getGroupByExpressionList()) {
			if (key instanceof Expression expression && !(key instanceof Column) && isExactKey(expression, table)
					&& !aliases.contains(QueryShapeAnalyzer.clean(Condition.onlyColumn(expression).getColumnName())) && text.startsWith(key + " ")
					&& Condition.isFixed(ConditionRewriter.parse("0" + text.substring(key.toString().length())))
					&& functions(text.substring(key.toString().length())).stream().noneMatch(AGGREGATES::contains)) {
				return true;
			}
		}
		return false;
	}

	/** 행마다 값이 하나로 정해지는 컬럼이나 자르는 식 */
	private static final String CUT = "(?is)(DATE|YEAR|MONTH|DAY|FLOOR)\\(.+\\)|CAST\\([\\w.`\"]+ AS date\\)|[\\w.`\"]+::date";

	/** 값이 같은 묶음 안에서 조건의 참·거짓도 같은지. 글자 컬럼은 콜레이션 때문에 다를 수 있어 뺀다. */
	private static boolean isExactKey(Expression key, TableInfo table) {
		Column column = Condition.onlyColumn(key);
		return column != null && (key instanceof Column || key.toString().matches(CUT))
				&& EXACT_TYPES.contains(table.columns().getOrDefault(QueryShapeAnalyzer.clean(column.getColumnName()), ""));
	}

	/**
	 * {@code WITH d AS (SELECT DATE(t) d, SUM(x) FROM c GROUP BY DATE(t)) SELECT * FROM d WHERE d = x}: 묶는 값만 거르는 바깥 조건은
	 * 안쪽 WHERE에 걸어도 남는 묶음이 같다. 묶지 않는 안쪽 쿼리는 행마다 같은 조건이다.
	 */
	private static void filterInside(PlainSelect select, Map<String, TableInfo> schema, List<String> changes) {
		PlainSelect inner = select.getJoins() == null && select.getWhere() != null ? body(select) : null;
		TableInfo table = inner == null ? null : onlyTable(inner, schema);
		if (table == null || inner.getDistinct() != null || inner.getLimit() != null || inner.getOffset() != null || inner.getFetch() != null || inner.getWithItemsList() != null
				|| inner.toString().toUpperCase().matches("(?s).*\\b(OVER|ROLLUP|CUBE|GROUPING SETS)\\b.*")) {
			return;
		}
		boolean grouped = inner.getGroupBy() != null;
		if (grouped && inner.getGroupBy().getGroupByExpressionList() == null) {
			return;
		}
		// 묶지 않는 집계는 거르면 결과 행의 값이 달라지는 것이 아니라 뜻이 달라진다
		if (!grouped && (inner.getHaving() != null || inner.getSelectItems().stream().anyMatch(item -> functions(item).stream().anyMatch(AGGREGATES::contains)))) {
			return;
		}
		Set<String> keys = !grouped ? Set.of() : ((List<?>) inner.getGroupBy().getGroupByExpressionList()).stream().map(Object::toString).collect(Collectors.toSet());
		Map<String, Expression> outputs = new HashMap<>();
		Set<String> repeated = new HashSet<>();
		for (SelectItem<?> item : inner.getSelectItems()) {
			Expression value = item.getExpression();
			String alias = item.getAlias() == null ? null : item.getAlias().getName();
			String name = alias != null ? QueryShapeAnalyzer.clean(alias) : value instanceof Column column ? QueryShapeAnalyzer.clean(column.getColumnName()) : null;
			if (name == null) {
				continue;
			}
			// GROUP BY의 이름은 테이블에 같은 컬럼이 없을 때만 별칭을 가리킨다
			boolean usable = grouped ? (keys.contains(value.toString()) || alias != null && keys.contains(alias) && !table.columns().containsKey(name)) && isExactKey(value, table)
					: value instanceof Column || Condition.onlyColumn(value) != null && value.toString().matches(CUT);
			if (outputs.put(name, value) != null || !usable) {
				repeated.add(name);
			}
		}
		outputs.keySet().removeAll(repeated);
		List<Expression> moved = new ArrayList<>();
		List<Expression> before = new ArrayList<>();
		List<Expression> kept = new ArrayList<>();
		for (Expression each : OrRule.split(select.getWhere(), false)) {
			Expression pushed = pushed(each, outputs);
			if (pushed == null) {
				kept.add(each);
			}
			else {
				before.add(ConditionRewriter.parse(each.toString()));
				moved.add(pushed);
			}
		}
		// 컬럼과 값의 비교뿐이면 DB가 스스로 안쪽에 넣는다. 식으로 감싼 조건이 있을 때만 옮긴다
		if (moved.stream().noneMatch(StructureRule::wraps)) {
			return;
		}
		inner.setWhere(Stream.concat(Stream.ofNullable(inner.getWhere()), moved.stream()).map(StructureRule::grouped).reduce(AndExpression::new).orElseThrow());
		select.setWhere(kept.stream().map(StructureRule::grouped).reduce(AndExpression::new).orElse(null));
		changes.add("바깥에서 거르던 `" + before.stream().map(Object::toString).collect(Collectors.joining(" AND "))
				+ "`를 안쪽 WHERE로 옮겨, " + (grouped ? "묶기 전에 " : "읽을 때 ") + "행을 거릅니다.");
	}

	private static boolean wraps(Expression condition) {
		Expression left = switch (condition) {
			case BinaryExpression both -> both.getLeftExpression();
			case Between between -> between.getLeftExpression();
			case InExpression in -> in.getLeftExpression();
			default -> condition;
		};
		return !(Condition.plain(left) instanceof Column);
	}

	/** 안쪽에 그대로 걸 수 있는 꼴의 조건. 컬럼이 아닌 식으로 만든 값은 그 이름이 맨 앞에 있는 비교만 옮긴다. 옮길 수 없으면 null */
	private static Expression pushed(Expression condition, Map<String, Expression> outputs) {
		List<Column> used = columns(condition);
		String text = condition.toString();
		if (used.isEmpty() || text.toUpperCase().contains("SELECT") || text.toUpperCase().matches("(?s).*\\b(RAND|RANDOM|SYSDATE|UUID|CLOCK_TIMESTAMP|NEXTVAL)\\b.*")
				|| functions(condition).stream().anyMatch(AGGREGATES::contains) || !used.stream().allMatch(column -> outputs.containsKey(QueryShapeAnalyzer.clean(column.getColumnName())))) {
			return null;
		}
		if (used.stream().allMatch(column -> outputs.get(QueryShapeAnalyzer.clean(column.getColumnName())) instanceof Column)) {
			Expression copy = ConditionRewriter.parse(text);
			columns(copy).forEach(column -> {
				Column source = (Column) outputs.get(QueryShapeAnalyzer.clean(column.getColumnName()));
				column.setTable(source.getTable());
				column.setColumnName(source.getColumnName());
			});
			return copy;
		}
		String name = used.getFirst().toString();
		return used.size() == 1 && text.startsWith(name + " ") ? ConditionRewriter.parse(outputs.get(QueryShapeAnalyzer.clean(used.getFirst().getColumnName())) + text.substring(name.length())) : null;
	}

	/** FROM에 있는 하나뿐인 서브쿼리나 WITH의 본문. 아니면 null */
	private static PlainSelect body(PlainSelect select) {
		if (select.getFromItem() instanceof ParenthesedSelect from && from.getSelect() instanceof PlainSelect plain && select.getWithItemsList() == null && from.getLimit() == null) {
			return plain;
		}
		if (select.getFromItem() instanceof Table used && select.getWithItemsList() != null && select.getWithItemsList().size() == 1) {
			WithItem<?> with = select.getWithItemsList().getFirst();
			String rest = select.getSelectItems() + " " + select.getWhere() + " " + select.getOrderByElements() + " " + select.getHaving();
			if (!with.isRecursive() && with.getWithItemList() == null && QueryShapeAnalyzer.clean(with.getAliasName()).equals(QueryShapeAnalyzer.clean(used.getName()))
					&& !rest.toUpperCase().contains("SELECT") && with.getSelect() instanceof ParenthesedSelect wrapped && wrapped.getSelect() instanceof PlainSelect plain) {
				return plain;
			}
		}
		return null;
	}

	/** 묶지도 집계하지도 않는 HAVING은 WHERE와 같은 행을 고르지만, 읽은 뒤에야 거른다. */
	private static void havingWithoutGroups(PlainSelect select, List<String> changes) {
		if (select.getHaving() == null || select.getGroupBy() != null || select.getWhere() != null || select.getDistinct() != null
				|| !select.getSelectItems().stream().allMatch(item -> item.getExpression() instanceof Column && item.getAlias() == null)
				|| functions(select.getHaving()).stream().anyMatch(AGGREGATES::contains) || select.getHaving().toString().toUpperCase().contains("SELECT")
				|| !columns(select.getHaving()).stream().allMatch(column -> select.getSelectItems().stream()
					.anyMatch(item -> item.getExpression().toString().equals(column.toString())))) {
			return;
		}
		select.setWhere(select.getHaving());
		select.setHaving(null);
		changes.add("묶지 않는 HAVING 조건을 WHERE로 옮겨, 읽을 때 바로 거릅니다.");
	}

	private static Expression grouped(Expression condition) {
		return condition instanceof net.sf.jsqlparser.expression.operators.conditional.OrExpression ? new ParenthesedExpressionList<>(condition) : condition;
	}

	private static final Set<String> EXACT_TYPES = Set.of("tinyint", "smallint", "mediumint", "int", "bigint", "date", "datetime", "timestamp");

	/** 창 함수의 PARTITION BY 컬럼만 거르는 바깥 조건은, 번호를 매기기 전에 걸어도 남는 묶음과 번호가 같다. */
	private static void filterBeforeNumbering(PlainSelect select, Map<String, TableInfo> schema, List<String> changes) {
		if (select.getJoins() != null || select.getWhere() == null || !(select.getFromItem() instanceof ParenthesedSelect from)
				|| !(from.getSelect() instanceof PlainSelect inner) || inner.getGroupBy() != null || inner.getHaving() != null || inner.getDistinct() != null
				|| inner.getLimit() != null || inner.getOffset() != null || inner.getFetch() != null || inner.getWithItemsList() != null || from.getLimit() != null) {
			return;
		}
		Set<String> partition = null;
		Map<String, Column> outputs = new HashMap<>();
		Set<String> repeated = new HashSet<>();
		for (SelectItem<?> item : inner.getSelectItems()) {
			if (item.getExpression() instanceof AnalyticExpression window) {
				if (window.getPartitionExpressionList() == null) {
					return;
				}
				Set<String> keys = ((List<?>) window.getPartitionExpressionList()).stream().map(Object::toString).collect(Collectors.toSet());
				partition = partition == null ? keys : partition.stream().filter(keys::contains).collect(Collectors.toSet());
				continue;
			}
			if (item.getExpression().toString().toUpperCase().matches("(?s).*\\bOVER\\b.*") || functions(item).stream().anyMatch(AGGREGATES::contains)) {
				return;
			}
			if (item.getExpression() instanceof Column column) {
				String name = QueryShapeAnalyzer.clean(item.getAlias() == null ? column.getColumnName() : item.getAlias().getName());
				if (outputs.put(name, column) != null) {
					repeated.add(name);
				}
			}
		}
		TableInfo table = partition == null ? null : onlyTable(inner, schema);
		if (table == null) {
			return;
		}
		outputs.keySet().removeAll(repeated);
		// 글자 컬럼은 콜레이션에 따라 같은 묶음 안에서도 조건 결과가 다를 수 있다
		outputs.values().removeIf(column -> !EXACT_TYPES.contains(table.columns().getOrDefault(QueryShapeAnalyzer.clean(column.getColumnName()), "")));
		List<Expression> moved = new ArrayList<>();
		List<Expression> kept = new ArrayList<>();
		for (Expression each : OrRule.split(select.getWhere(), false)) {
			List<Column> used = columns(each);
			Set<String> keys = partition;
			boolean usable = !used.isEmpty() && functions(each).stream().allMatch(name -> name.equals("in")) && !each.toString().toUpperCase().contains("SELECT")
					&& used.stream().allMatch(column -> outputs.containsKey(QueryShapeAnalyzer.clean(column.getColumnName()))
							&& keys.contains(outputs.get(QueryShapeAnalyzer.clean(column.getColumnName())).toString()));
			(usable ? moved : kept).add(each);
		}
		if (moved.isEmpty()) {
			return;
		}
		String before = moved.stream().map(Object::toString).collect(Collectors.joining(" AND "));
		for (Expression each : moved) {
			for (Column column : columns(each)) {
				Column source = outputs.get(QueryShapeAnalyzer.clean(column.getColumnName()));
				column.setTable(source.getTable());
				column.setColumnName(source.getColumnName());
			}
		}
		inner.setWhere(Stream.concat(Stream.ofNullable(inner.getWhere()), moved.stream()).map(StructureRule::grouped).reduce(AndExpression::new).orElseThrow());
		select.setWhere(kept.stream().map(StructureRule::grouped).reduce(AndExpression::new).orElse(null));
		changes.add("바깥에서 거르던 `" + before + "`는 PARTITION BY 컬럼 조건이라 안으로 옮겨, 번호를 매기기 전에 행을 거릅니다.");
	}

	/** 기본 키가 결과에 있으면 겹치는 행이 없다. */
	private static void distinctKey(PlainSelect select, Map<String, TableInfo> schema, List<String> changes) {
		TableInfo table = select.getDistinct() == null || select.getDistinct().getOnSelectItems() != null || select.getGroupBy() != null ? null : onlyTable(select, schema);
		Set<String> selected = select.getSelectItems().stream().filter(item -> item.getExpression() instanceof Column)
			.map(item -> QueryShapeAnalyzer.clean(((Column) item.getExpression()).getColumnName())).collect(Collectors.toSet());
		boolean all = select.getSelectItems().size() == 1 && select.getSelectItems().getFirst().getExpression() instanceof AllColumns;
		if (table != null && !primaryKey(table).isEmpty() && (all || selected.containsAll(primaryKey(table)))) {
			select.setDistinct(null);
			changes.add("결과에 기본 키가 있어 겹치는 행이 없으므로 DISTINCT를 뺍니다.");
		}
	}

	private static void countedKey(PlainSelect select, Map<String, TableInfo> schema, List<String> changes) {
		TableInfo table = onlyTable(select, schema);
		if (table == null || primaryKey(table).size() != 1) {
			return;
		}
		for (var item : select.getSelectItems()) {
			if (item.getExpression() instanceof Function count && "COUNT".equalsIgnoreCase(count.getName()) && count.isDistinct() && count.getParameters().size() == 1
					&& count.getParameters().get(0) instanceof Column column && QueryShapeAnalyzer.clean(column.getColumnName()).equals(primaryKey(table).getFirst())) {
				changes.add("기본 키는 겹치지 않으므로 `" + count + "`에서 DISTINCT를 뺍니다.");
				count.setDistinct(false);
			}
		}
	}

	/** {@code ORDER BY id + 0}은 {@code ORDER BY id}와 순서가 같지만 인덱스 순서를 쓰지 못한다. */
	private static void sortedByPlainColumn(PlainSelect select, Map<String, TableInfo> schema, List<String> changes) {
		TableInfo table = select.getOrderByElements() == null || select.getGroupBy() != null || select.getDistinct() != null ? null : onlyTable(select, schema);
		if (table == null) {
			return;
		}
		Condition.Columns columns = new Condition.Columns(Map.of(QueryShapeAnalyzer.clean(((Table) select.getFromItem()).getAlias() == null ? ((Table) select.getFromItem()).getName()
				: select.getFromItem().getAlias().getName()), table));
		for (int i = select.getOrderByElements().size() - 2; i >= 0; i--) {
			OrderByElement coarse = select.getOrderByElements().get(i);
			OrderByElement fine = select.getOrderByElements().get(i + 1);
			if (fine.getExpression() instanceof Column column && !columns.isPostgres() && columns.isTime(column) && coarse.isAsc() == fine.isAsc()
					&& coarse.getNullOrdering() == fine.getNullOrdering() && coarsens(coarse.getExpression(), column)
					&& select.getSelectItems().stream().noneMatch(item -> item.getAlias() != null)) {
				changes.add("`" + coarse.getExpression() + "` 순서는 `" + column + "` 순서에 이미 들어 있어 뺍니다.");
				select.getOrderByElements().remove(i);
			}
		}
		for (OrderByElement order : select.getOrderByElements()) {
			Expression sorted = Condition.plain(order.getExpression());
			if ((sorted instanceof Addition || sorted instanceof Subtraction) && ((BinaryExpression) sorted).getRightExpression() instanceof LongValue
					&& ((BinaryExpression) sorted).getLeftExpression() instanceof Column column && columns.isInteger(column)
					&& select.getSelectItems().stream().noneMatch(item -> item.getAlias() != null)) {
				changes.add("`ORDER BY " + sorted + "`는 `" + column + "` 순서와 같으므로 컬럼으로 정렬합니다.");
				order.setExpression(column);
			}
		}
	}

	/** 시각을 날짜나 연도로 자른 값은 시각이 커질수록 줄어들지 않는다. */
	private static boolean coarsens(Expression coarse, Column column) {
		String shape = coarse.toString().replace(column.toString(), "@").toUpperCase();
		return shape.equals("DATE(@)") || shape.equals("YEAR(@)") || shape.equals("CAST(@ AS DATE)") || shape.equals("@::DATE");
	}

	/** 유니크 키로 붙인 LEFT JOIN은 행을 늘리거나 줄이지 않는다. 쓰는 곳이 없으면 뺀다. PostgreSQL은 스스로 뺀다. */
	private static void unusedJoin(PlainSelect select, Map<String, TableInfo> schema, boolean postgres, List<String> changes) {
		if (postgres || select.getJoins() == null || select.getSelectItems().stream().anyMatch(item -> item.getExpression() instanceof AllColumns)) {
			return;
		}
		for (Join join : List.copyOf(select.getJoins()).reversed()) {
			if (!join.isLeft() || !(join.getFromItem() instanceof Table table) || !schema.containsKey(QueryShapeAnalyzer.clean(table.getName())) || join.getOnExpressions().size() != 1) {
				continue;
			}
			String alias = QueryShapeAnalyzer.clean(table.getAlias() == null ? table.getName() : table.getAlias().getName());
			Set<String> fixed = new HashSet<>();
			for (Expression each : OrRule.split(join.getOnExpressions().iterator().next(), false)) {
				if (each instanceof EqualsTo equality) {
					keyColumn(equality.getLeftExpression(), equality.getRightExpression(), alias).ifPresent(fixed::add);
					keyColumn(equality.getRightExpression(), equality.getLeftExpression(), alias).ifPresent(fixed::add);
				}
			}
			boolean single = schema.get(QueryShapeAnalyzer.clean(table.getName())).indexes().stream().anyMatch(index -> index.unique() && fixed.containsAll(index.columns()));
			List<Join> others = select.getJoins().stream().filter(other -> other != join).toList();
			List<Join> before = select.getJoins();
			select.setJoins(others.isEmpty() ? null : others);
			// 별칭을 안 붙인 컬럼은 어느 테이블 것인지 이름만으로 확인할 수 없어, 이 테이블에 있는 이름이면 쓰는 것으로 본다
			Set<String> names = schema.get(QueryShapeAnalyzer.clean(table.getName())).columns().keySet();
			String rest = select.toString().toLowerCase().replace("`", "");
			boolean used = rest.matches("(?s).*(?<![\\w.])" + java.util.regex.Pattern.quote(alias) + "\\..*")
					|| names.stream().anyMatch(name -> rest.matches("(?s).*(?<![\\w.])" + java.util.regex.Pattern.quote(name) + "(?!\\w).*"));
			if (!single || used) {
				select.setJoins(before);
				continue;
			}
			changes.add("`" + table + "`은 유니크 키로 붙여 행 수가 바뀌지 않고 쓰는 컬럼도 없으므로 LEFT JOIN을 뺍니다.");
		}
	}

	private static Optional<String> keyColumn(Expression key, Expression value, String alias) {
		boolean own = key instanceof Column column && column.getTable() != null && alias.equals(QueryShapeAnalyzer.clean(column.getTable().getName()));
		boolean outside = value instanceof Column other && other.getTable() != null && !alias.equals(QueryShapeAnalyzer.clean(other.getTable().getName())) || Condition.isConstant(value);
		return own && outside ? Optional.of(QueryShapeAnalyzer.clean(((Column) key).getColumnName())) : Optional.empty();
	}

	/** {@code SELECT COUNT(*) FROM (SELECT ... ORDER BY ...)}: 세기만 할 때는 순서가 필요 없다. */
	private static void sortedBeforeCounting(PlainSelect select, List<String> changes) {
		boolean counts = select.getSelectItems().size() == 1 && select.getSelectItems().getFirst().getExpression() instanceof Function count && "COUNT".equalsIgnoreCase(count.getName());
		if (counts && select.getJoins() == null && select.getFromItem() instanceof ParenthesedSelect from && from.getSelect() instanceof PlainSelect inner && inner.getOrderByElements() != null
				&& inner.getLimit() == null && inner.getOffset() == null && inner.getFetch() == null && inner.getDistinct() == null) {
			inner.setOrderByElements(null);
			changes.add("개수만 세므로 안쪽 쿼리의 ORDER BY를 뺍니다.");
		}
	}

	/** PostgreSQL은 OFFSET 0이 있으면 바깥 조건을 서브쿼리 안으로 넣지 않는다. */
	private static void emptyOffset(PlainSelect select, boolean postgres, List<String> changes) {
		if (postgres && select.getFromItem() instanceof ParenthesedSelect from && from.getSelect() instanceof PlainSelect inner && inner.getOffset() != null
				&& "0".equals(String.valueOf(inner.getOffset().getOffset())) && inner.getLimit() == null) {
			inner.setOffset(null);
			changes.add("서브쿼리의 OFFSET 0을 빼서, 바깥 조건이 서브쿼리 안에서 먼저 걸리게 합니다.");
		}
	}

	private static void materialized(Select select, boolean postgres, List<String> changes) {
		for (WithItem<?> with : postgres && select.getWithItemsList() != null ? select.getWithItemsList() : List.<WithItem<?>>of()) {
			if (with.isMaterialized() && !functions(select.toString()).contains("random")) {
				with.setMaterialized(false);
				changes.add("`" + with.getAliasName() + "`의 MATERIALIZED를 빼서, 바깥 조건이 WITH 안에서 먼저 걸리게 합니다.");
			}
		}
	}

	/** {@code (A) UNION ALL (B) ORDER BY x LIMIT n}: 갈래마다 앞의 n행만 있으면 된다. */
	private static void limitedUnion(Select select, List<String> changes) {
		if (!(select instanceof SetOperationList union) || union.getLimit() == null || union.getOrderByElements() == null || union.getLimit().getOffset() != null
				|| union.getLimit().getByExpressions() != null || !(union.getLimit().getRowCount() instanceof LongValue count) || !union.getOperations().stream().allMatch(each -> each instanceof UnionOp op && op.isAll())) {
			return;
		}
		long rows = count.getValue();
		if (union.getOffset() != null) {
			if (!(union.getOffset().getOffset() instanceof LongValue skipped)) {
				return;
			}
			rows += skipped.getValue();
		}
		List<PlainSelect> branches = new ArrayList<>();
		for (Select each : union.getSelects()) {
			PlainSelect branch = each instanceof PlainSelect plain ? plain : each instanceof ParenthesedSelect group && group.getSelect() instanceof PlainSelect inner ? inner : null;
			if (branch == null || branch.getLimit() != null || branch.getOrderByElements() != null || branch.getFetch() != null || branch.getOffset() != null) {
				return;
			}
			branches.add(branch);
		}
		// 정렬 컬럼이 갈래마다 같은 이름의 컬럼이어야 갈래 안에서도 같은 순서로 자를 수 있다
		List<String> sorted = union.getOrderByElements().stream().map(order -> order.getExpression().toString()).toList();
		boolean plain = branches.stream().allMatch(branch -> sorted.stream().allMatch(name -> branch.getSelectItems().stream()
			.anyMatch(item -> item.getExpression() instanceof Column column && item.getAlias() == null && column.getColumnName().equals(name))));
		if (!plain) {
			return;
		}
		List<Select> limited = new ArrayList<>();
		for (PlainSelect branch : branches) {
			branch.setOrderByElements(union.getOrderByElements());
			branch.setLimit(new Limit().withRowCount(new LongValue(rows)));
			limited.add(new ParenthesedSelect().withSelect(branch));
		}
		union.setSelects(limited);
		changes.add("UNION ALL의 갈래마다 앞의 " + rows + "행만 읽은 뒤 합칩니다.");
	}

	private static TableInfo onlyTable(PlainSelect select, Map<String, TableInfo> schema) {
		return select.getJoins() == null && select.getFromItem() instanceof Table table ? schema.get(QueryShapeAnalyzer.clean(table.getName())) : null;
	}

	private static List<String> primaryKey(TableInfo table) {
		return table.indexes().stream().filter(index -> index.name().equals("PRIMARY")).map(index -> index.columns()).findFirst().orElse(List.of());
	}

	private static List<Column> columns(Expression expression) {
		List<Column> found = new ArrayList<>();
		expression.accept(new ExpressionVisitorAdapter<Void>() {
			@Override
			public <S> Void visit(Column column, S context) {
				found.add(column);
				return null;
			}
		}, null);
		return found;
	}

	private static Set<String> functions(Object expression) {
		return java.util.regex.Pattern.compile("(\\w+)\\s*\\(").matcher(expression.toString().toLowerCase()).results().map(match -> match.group(1)).collect(Collectors.toSet());
	}

}
