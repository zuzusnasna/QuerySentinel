package com.querysentinel.advisor;

import com.querysentinel.measure.TableInfo;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.sf.jsqlparser.expression.AnalyticExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.operators.relational.ComparisonOperator;
import net.sf.jsqlparser.expression.operators.relational.MinorThan;
import net.sf.jsqlparser.expression.operators.relational.MinorThanEquals;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.GroupByElement;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.WithItem;

/**
 * 행을 불렸다가 다시 줄이는 구조를, 처음부터 필요한 행만 다루게 바꾼다. 결과가 같다고 스키마(기본 키, 자료형)로 확인되는
 * 꼴만 바꾸고, 조금이라도 다르면 그대로 둔다.
 */
final class RelationRule {

	private static final Set<String> INTEGERS = Set.of("tinyint", "smallint", "mediumint", "int", "bigint");

	private static final Set<String> AGGREGATES = Set.of("count", "sum", "avg", "min", "max");

	/** 실행할 때마다 값이 달라지는 함수 */
	private static final String VOLATILE = "(?is).*\\b(RAND|RANDOM|SYSDATE|UUID|CLOCK_TIMESTAMP|NEXTVAL)\\b.*";

	private RelationRule() {
	}

	static void apply(Select select, Map<String, TableInfo> schema, List<String> changes) {
		if (select instanceof PlainSelect plain) {
			existsInsteadOfDistinct(plain, schema, changes);
			latestPerGroup(plain, schema, changes);
			firstOfAll(plain, schema, changes);
			aggregateAfterJoin(plain, schema, changes);
		}
	}

	/** {@code SELECT DISTINCT a.* FROM a JOIN b}: a의 기본 키가 결과에 있으면 "짝이 있는 a의 행"과 같다. */
	private static void existsInsteadOfDistinct(PlainSelect select, Map<String, TableInfo> schema, List<String> changes) {
		if (select.getDistinct() == null || select.getDistinct().getOnSelectItems() != null || select.getJoins() == null || select.getGroupBy() != null
				|| select.getHaving() != null || select.getWithItemsList() != null || select.getFetch() != null || select.toString().matches("(?is).*\\b(RAND|RANDOM|SYSDATE|UUID|CLOCK_TIMESTAMP|NEXTVAL|OVER)\\b.*")
				|| !(select.getFromItem() instanceof Table from) || !select.getJoins().stream().allMatch(RelationRule::isInner)) {
			return;
		}
		Map<String, TableInfo> tables = new LinkedHashMap<>();
		List<Table> others = select.getJoins().stream().map(join -> (Table) join.getFromItem()).toList();
		if (!add(tables, from, schema) || !others.stream().allMatch(table -> add(tables, table, schema))) {
			return;
		}
		String own = alias(from);
		List<String> key = primaryKey(tables.get(own));
		Set<String> selected = new java.util.HashSet<>();
		boolean all = false;
		for (SelectItem<?> item : select.getSelectItems()) {
			if (item.getExpression() instanceof AllTableColumns every && own.equals(clean(every.getTable().getName()))) {
				all = true;
			}
			else if (item.getExpression() instanceof Column column && own.equals(owner(column, tables))) {
				selected.add(clean(column.getColumnName()));
			}
			else {
				return;
			}
		}
		if (key.isEmpty() || !all && !selected.containsAll(key)) {
			return;
		}
		List<OrderByElement> order = select.getOrderByElements() == null ? List.of() : select.getOrderByElements();
		if (!order.stream().allMatch(each -> each.getExpression() instanceof Column column && own.equals(owner(column, tables)))) {
			return;
		}
		// 정렬 값이 같은 행 중 어느 것이 LIMIT에 들지는 실행 방식에 따라 달라진다
		if ((select.getLimit() != null || select.getOffset() != null)
				&& !order.stream().map(each -> clean(((Column) each.getExpression()).getColumnName())).toList().containsAll(key)) {
			return;
		}
		List<Expression> outer = new ArrayList<>();
		List<Expression> inner = new ArrayList<>();
		for (Expression each : conjuncts(select)) {
			Set<String> used = owners(each, tables);
			if (used == null) {
				return;
			}
			(used.stream().allMatch(own::equals) ? outer : inner).add(each);
		}
		String exists = "EXISTS (SELECT 1 FROM " + others.stream().map(Table::toString).collect(Collectors.joining(", "))
				+ (inner.isEmpty() ? "" : " WHERE " + inner.stream().map(Object::toString).collect(Collectors.joining(" AND "))) + ")";
		outer.add(ConditionRewriter.parse(exists));
		select.setDistinct(null);
		select.setJoins(null);
		select.setWhere(outer.stream().reduce(AndExpression::new).orElseThrow());
		changes.add("조인으로 행을 불린 뒤 DISTINCT로 다시 줄이는 대신, 짝이 있는지만 EXISTS로 확인합니다. 결과에 기본 키가 있어 행이 같습니다.");
	}

	/** 그룹마다 ROW_NUMBER() = 1인 행을 고르면, 모든 행에 번호를 매긴다. 기본 키 순서라면 그룹의 MAX, MIN 키만 읽으면 된다. */
	private static void latestPerGroup(PlainSelect select, Map<String, TableInfo> schema, List<String> changes) {
		if (select.getJoins() != null || select.getWhere() == null || !(select.getFromItem() instanceof ParenthesedSelect from)
				|| !(from.getSelect() instanceof PlainSelect inner) || !(inner.getFromItem() instanceof Table table) || inner.getJoins() != null
				|| inner.getGroupBy() != null || inner.getHaving() != null || inner.getDistinct() != null || inner.getOrderByElements() != null
				|| inner.getLimit() != null || inner.getOffset() != null || inner.getFetch() != null || inner.getWithItemsList() != null) {
			return;
		}
		Map<String, TableInfo> tables = new LinkedHashMap<>();
		if (!add(tables, table, schema) || primaryKey(tables.get(alias(table))).size() != 1) {
			return;
		}
		String key = primaryKey(tables.get(alias(table))).getFirst();
		SelectItem<?> numbered = null;
		for (SelectItem<?> item : inner.getSelectItems()) {
			if (item.getExpression() instanceof AnalyticExpression window && numbered == null && item.getAlias() != null && "ROW_NUMBER".equalsIgnoreCase(window.getName())
					&& window.getPartitionExpressionList() != null && window.getWindowElement() == null && window.getFilterExpression() == null
					&& window.getOrderByElements() != null && window.getOrderByElements().size() == 1
					&& window.getOrderByElements().getFirst().getExpression() instanceof Column sorted && key.equals(clean(sorted.getColumnName()))) {
				numbered = item;
			}
			else if (!(item.getExpression() instanceof Column)) {
				return;
			}
		}
		if (numbered == null || inner.getSelectItems().size() < 2) {
			return;
		}
		AnalyticExpression window = (AnalyticExpression) numbered.getExpression();
		List<?> partition = window.getPartitionExpressionList();
		String rank = clean(numbered.getAlias().getName());
		List<Expression> kept = new ArrayList<>(OrRule.split(select.getWhere(), false));
		boolean first = kept.removeIf(each -> each instanceof EqualsTo equals && equals.getLeftExpression() instanceof Column column
				&& rank.equals(clean(column.getColumnName())) && "1".equals(equals.getRightExpression().toString()));
		// 번호를 다른 곳에서도 쓰면 없앨 수 없다
		String rest = select.getSelectItems() + " " + kept + " " + select.getOrderByElements() + " " + select.getGroupBy() + " " + select.getHaving();
		if (!first || !partition.stream().allMatch(Column.class::isInstance) || select.getSelectItems().stream()
			.anyMatch(item -> item.getExpression() instanceof AllColumns || item.getExpression() instanceof AllTableColumns)
				|| rest.toLowerCase().matches("(?s).*\\b" + java.util.regex.Pattern.quote(rank) + "\\b.*")) {
			return;
		}
		Expression where = inner.getWhere();
		if (where != null && (owners(where, tables) == null || where.toString().matches(VOLATILE))) {
			return;
		}
		OrderByElement order = window.getOrderByElements().getFirst();
		String column = order.getExpression().toString();
		String picked = column + " IN (SELECT " + (order.isAsc() ? "MIN(" : "MAX(") + column + ") FROM " + table + (where == null ? "" : " WHERE " + where) + " GROUP BY "
				+ partition.stream().map(Object::toString).collect(Collectors.joining(", ")) + ")";
		inner.getSelectItems().remove(numbered);
		Expression condition = ConditionRewriter.parse(picked);
		inner.setWhere(where == null ? condition : new AndExpression(ConditionRewriter.parse("(" + where + ")"), condition));
		select.setWhere(kept.stream().reduce(AndExpression::new).orElse(null));
		changes.add("모든 행에 번호를 매겨 첫 행만 고르는 대신, 그룹마다 `" + (order.isAsc() ? "MIN" : "MAX") + "(" + column + ")`인 행만 읽습니다.");
	}

	/** 전체에 번호를 매겨 앞의 n개를 고르는 것은, 순서가 하나로 정해지면 {@code ORDER BY ... LIMIT n}과 같다. */
	private static void firstOfAll(PlainSelect select, Map<String, TableInfo> schema, List<String> changes) {
		if (select.getJoins() != null || select.getWhere() == null || !(select.getFromItem() instanceof ParenthesedSelect from)
				|| !(from.getSelect() instanceof PlainSelect inner) || !(inner.getFromItem() instanceof Table table) || inner.getJoins() != null
				|| inner.getGroupBy() != null || inner.getHaving() != null || inner.getDistinct() != null || inner.getOrderByElements() != null
				|| inner.getLimit() != null || inner.getOffset() != null || inner.getFetch() != null || inner.getWithItemsList() != null) {
			return;
		}
		Map<String, TableInfo> tables = new LinkedHashMap<>();
		if (!add(tables, table, schema) || inner.getWhere() != null && (inner.getWhere().toString().matches(VOLATILE) || inner.getWhere().toString().matches("(?is).*\\bSELECT\\b.*"))) {
			return;
		}
		SelectItem<?> numbered = null;
		for (SelectItem<?> item : inner.getSelectItems()) {
			if (item.getExpression() instanceof AnalyticExpression window && numbered == null && item.getAlias() != null && "ROW_NUMBER".equalsIgnoreCase(window.getName())
					&& (window.getPartitionExpressionList() == null || window.getPartitionExpressionList().isEmpty()) && window.getWindowElement() == null && window.getFilterExpression() == null
					&& window.getOrderByElements() != null) {
				numbered = item;
			}
			// 다른 이름을 붙이면 ORDER BY가 그 이름을 가리킬 수 있다
			else if (!(item.getExpression() instanceof Column column && (item.getAlias() == null || clean(item.getAlias().getName()).equals(clean(column.getColumnName()))))) {
				return;
			}
		}
		if (numbered == null || inner.getSelectItems().size() < 2) {
			return;
		}
		List<OrderByElement> order = ((AnalyticExpression) numbered.getExpression()).getOrderByElements();
		List<String> sorted = order.stream().map(each -> each.getExpression() instanceof Column column ? clean(column.getColumnName()) : "").toList();
		List<String> key = primaryKey(tables.get(alias(table)));
		if (key.isEmpty() || sorted.contains("") || !sorted.containsAll(key)) {
			return;
		}
		String rank = clean(numbered.getAlias().getName());
		List<Expression> kept = new ArrayList<>(OrRule.split(select.getWhere(), false));
		Long limit = null;
		for (Expression each : kept) {
			if ((each instanceof MinorThan || each instanceof MinorThanEquals) && each instanceof ComparisonOperator compared
					&& compared.getLeftExpression() instanceof Column column && rank.equals(clean(column.getColumnName()))
					&& compared.getRightExpression() instanceof LongValue value) {
				limit = each instanceof MinorThan ? value.getValue() - 1 : value.getValue();
				kept.remove(each);
				break;
			}
		}
		String rest = select.getSelectItems() + " " + kept + " " + select.getOrderByElements() + " " + select.getGroupBy() + " " + select.getHaving();
		if (limit == null || limit <= 0 || select.getSelectItems().stream()
			.anyMatch(item -> item.getExpression() instanceof AllColumns || item.getExpression() instanceof AllTableColumns)
				|| rest.toLowerCase().matches("(?s).*\\b" + java.util.regex.Pattern.quote(rank) + "\\b.*")) {
			return;
		}
		inner.getSelectItems().remove(numbered);
		inner.setOrderByElements(order);
		Limit first = new Limit();
		first.setRowCount(new LongValue(limit));
		inner.setLimit(first);
		select.setWhere(kept.stream().reduce(AndExpression::new).orElse(null));
		changes.add("전체 행에 번호를 매긴 뒤 고르는 대신, 정렬해 앞의 " + limit + "행만 읽습니다. 정렬에 기본 키가 있어 고르는 행이 같습니다.");
	}

	/** {@code p JOIN (SELECT k, SUM(x) FROM c GROUP BY k) ON k = p.id WHERE p의 조건}: 먼저 조인하면 필요한 그룹만 집계한다. */
	private static void aggregateAfterJoin(PlainSelect select, Map<String, TableInfo> schema, List<String> changes) {
		if (select.getWhere() == null || select.getDistinct() != null || select.getGroupBy() != null || select.getHaving() != null || select.getFetch() != null
				|| select.getJoins() == null || select.getJoins().size() != 1 || !(select.getFromItem() instanceof Table parent) || !isInner(select.getJoins().getFirst(), false)
				|| select.getJoins().getFirst().getOnExpressions().size() != 1) {
			return;
		}
		Join join = select.getJoins().getFirst();
		PlainSelect inner = null;
		String name = null;
		if (join.getFromItem() instanceof ParenthesedSelect derived && derived.getSelect() instanceof PlainSelect body && derived.getAlias() != null && select.getWithItemsList() == null) {
			inner = body;
			name = clean(derived.getAlias().getName());
		}
		else if (join.getFromItem() instanceof Table used && select.getWithItemsList() != null && select.getWithItemsList().size() == 1) {
			WithItem<?> with = select.getWithItemsList().getFirst();
			if (!with.isRecursive() && with.getWithItemList() == null && clean(with.getAliasName()).equals(clean(used.getName()))
					&& with.getSelect() instanceof ParenthesedSelect wrapped && wrapped.getSelect() instanceof PlainSelect body) {
				inner = body;
				name = alias(used);
			}
		}
		if (inner == null || !(inner.getFromItem() instanceof Table child) || inner.getJoins() != null || inner.getHaving() != null || inner.getDistinct() != null
				|| inner.getOrderByElements() != null || inner.getLimit() != null || inner.getOffset() != null || inner.getWithItemsList() != null
				|| inner.getGroupBy() == null || inner.getGroupBy().getGroupByExpressionList() == null || inner.getGroupBy().getGroupByExpressionList().size() != 1
				|| !(inner.getGroupBy().getGroupByExpressionList().get(0) instanceof Column grouped)) {
			return;
		}
		Map<String, TableInfo> own = new LinkedHashMap<>();
		Map<String, TableInfo> below = new LinkedHashMap<>();
		if (!add(own, parent, schema) || !add(below, child, schema) || primaryKey(own.get(alias(parent))).size() != 1) {
			return;
		}
		String key = primaryKey(own.get(alias(parent))).getFirst();
		String group = clean(grouped.getColumnName());
		String type = below.get(alias(child)).columns().getOrDefault(group, "");
		if (!INTEGERS.contains(type) || !INTEGERS.contains(own.get(alias(parent)).columns().get(key))) {
			return;
		}
		Map<String, Expression> values = new LinkedHashMap<>();
		String keyName = null;
		for (SelectItem<?> item : inner.getSelectItems()) {
			if (item.getExpression() instanceof Column column && group.equals(clean(column.getColumnName()))) {
				keyName = item.getAlias() == null ? group : clean(item.getAlias().getName());
			}
			else if (item.getExpression() instanceof Function aggregate && item.getAlias() != null && AGGREGATES.contains(aggregate.getName().toLowerCase())
					&& owners(aggregate, below) != null) {
				values.put(clean(item.getAlias().getName()), aggregate);
			}
			else {
				return;
			}
		}
		Expression filter = inner.getWhere();
		if (keyName == null || filter != null && owners(filter, below) == null || !(join.getOnExpressions().iterator().next() instanceof EqualsTo on)
				|| !matches(on, name, keyName, alias(parent), key)) {
			return;
		}
		for (Expression each : OrRule.split(select.getWhere(), false)) {
			if (owners(each, own) == null) {
				return;
			}
		}
		List<OrderByElement> order = select.getOrderByElements() == null ? List.of() : select.getOrderByElements();
		if (!order.stream().allMatch(each -> each.getExpression() instanceof Column column && alias(parent).equals(owner(column, own)))) {
			return;
		}
		if ((select.getLimit() != null || select.getOffset() != null)
				&& order.stream().noneMatch(each -> key.equals(clean(((Column) each.getExpression()).getColumnName())))) {
			return;
		}
		// 안쪽의 컬럼 이름은 바깥 테이블과 겹칠 수 있어 새 별칭을 붙인다
		values.values().forEach(value -> qualify(value, "qs_c"));
		if (filter != null) {
			qualify(filter, "qs_c");
		}
		String parentKey = (parent.getAlias() == null ? parent.getName() : parent.getAlias().getName()) + "." + key;
		List<SelectItem<?>> items = new ArrayList<>();
		for (SelectItem<?> item : select.getSelectItems()) {
			if (!(item.getExpression() instanceof Column column)) {
				return;
			}
			String qualifier = column.getTable() == null || column.getTable().getName() == null ? null : clean(column.getTable().getName());
			String selected = clean(column.getColumnName());
			boolean aggregated = name.equals(qualifier) || qualifier == null && !own.get(alias(parent)).columns().containsKey(selected);
			if (!aggregated) {
				items.add(item);
				continue;
			}
			String value = values.containsKey(selected) ? values.get(selected).toString() : selected.equals(keyName) ? parentKey : null;
			if (value == null) {
				return;
			}
			items.add(SelectItem.from(ConditionRewriter.parse(value),
					item.getAlias() == null ? new net.sf.jsqlparser.expression.Alias(column.getColumnName(), true) : item.getAlias()));
		}
		Table joined = new Table(child.getName());
		joined.setAlias(new net.sf.jsqlparser.expression.Alias("qs_c", true));
		Join rewritten = new Join().withInner(true);
		rewritten.setFromItem(joined);
		rewritten.addOnExpression(ConditionRewriter.parse("qs_c." + grouped.getColumnName() + " = " + parentKey));
		select.setSelectItems(items);
		select.setJoins(List.of(rewritten));
		select.setWithItemsList(null);
		if (filter != null) {
			select.setWhere(new AndExpression(ConditionRewriter.parse("(" + select.getWhere() + ")"), ConditionRewriter.parse("(" + filter + ")")));
		}
		GroupByElement groupBy = new GroupByElement();
		groupBy.addGroupByExpression(ConditionRewriter.parse(parentKey + " IS NULL") instanceof net.sf.jsqlparser.expression.operators.relational.IsNullExpression test
				? test.getLeftExpression() : null);
		select.setGroupByElement(groupBy);
		changes.add("`" + name + "`가 테이블 전체를 집계한 뒤 조인하는 대신, 먼저 조인해 조건에 맞는 행만 집계합니다.");
	}

	private static boolean matches(EqualsTo on, String name, String keyName, String parent, String key) {
		String left = on.getLeftExpression().toString().replace("`", "").toLowerCase();
		String right = on.getRightExpression().toString().replace("`", "").toLowerCase();
		String grouped = name + "." + keyName;
		String primary = parent + "." + key;
		return left.equals(grouped) && right.equals(primary) || right.equals(grouped) && left.equals(primary);
	}

	private static void qualify(Expression expression, String alias) {
		columns(expression).forEach(column -> column.setTable(new Table(alias)));
	}

	static boolean isInner(Join join) {
		return isInner(join, true);
	}

	private static boolean isInner(Join join, boolean table) {
		return !join.isLeft() && !join.isRight() && !join.isFull() && !join.isOuter() && !join.isNatural() && !join.isCross() && !join.isApply()
				&& join.getUsingColumns().isEmpty() && (!table || join.getFromItem() instanceof Table);
	}

	private static List<Expression> conjuncts(PlainSelect select) {
		List<Expression> found = new ArrayList<>();
		select.getJoins().forEach(join -> join.getOnExpressions().forEach(on -> found.addAll(OrRule.split(on, false))));
		if (select.getWhere() != null) {
			found.addAll(OrRule.split(select.getWhere(), false));
		}
		return found;
	}

	/** 별칭으로 테이블을 담는다. 스키마에 없거나 별칭이 겹치면 거짓 */
	static boolean add(Map<String, TableInfo> tables, Table table, Map<String, TableInfo> schema) {
		TableInfo info = schema.get(clean(table.getName()));
		return info != null && tables.put(alias(table), info) == null;
	}

	static String alias(Table table) {
		return clean(table.getAlias() == null ? table.getName() : table.getAlias().getName());
	}

	/** 컬럼이 속한 테이블의 별칭. 정할 수 없으면 null */
	static String owner(Column column, Map<String, TableInfo> tables) {
		String name = clean(column.getColumnName());
		String qualifier = column.getTable() == null || column.getTable().getName() == null ? null : clean(column.getTable().getName());
		List<String> found = tables.entrySet().stream().filter(entry -> qualifier == null || entry.getKey().equals(qualifier))
			.filter(entry -> entry.getValue().columns().containsKey(name)).map(Map.Entry::getKey).toList();
		return found.size() == 1 ? found.getFirst() : null;
	}

	/** 식이 쓰는 테이블의 별칭들. 서브쿼리가 있거나 어느 테이블인지 모르는 컬럼이 있으면 null */
	static Set<String> owners(Expression expression, Map<String, TableInfo> tables) {
		if (expression.toString().matches("(?is).*\\bSELECT\\b.*")) {
			return null;
		}
		Set<String> found = new java.util.LinkedHashSet<>();
		for (Column column : columns(expression)) {
			found.add(owner(column, tables));
		}
		return found.contains(null) ? null : found;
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

	static List<String> primaryKey(TableInfo table) {
		return table.indexes().stream().filter(index -> index.name().equals("PRIMARY")).map(index -> index.columns()).findFirst().orElse(List.of());
	}

	private static String clean(String identifier) {
		return QueryShapeAnalyzer.clean(identifier);
	}

}
