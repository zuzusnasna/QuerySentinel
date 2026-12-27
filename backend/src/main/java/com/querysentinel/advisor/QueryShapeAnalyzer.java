package com.querysentinel.advisor;

import com.querysentinel.advisor.TableUsage.SortColumn;
import com.querysentinel.measure.TableInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.sf.jsqlparser.expression.AnalyticExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.operators.relational.ComparisonOperator;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.operators.relational.ExistsExpression;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.LateralSubSelect;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SetOperationList;

/** 구문 트리에서 테이블별 조건, 조인, 정렬, 그룹 컬럼을 모은다. OR는 모든 갈래에 조건이 있는 테이블만 따로 담는다. */
class QueryShapeAnalyzer {

	static final Set<String> NUMBERS = Set.of("tinyint", "smallint", "mediumint", "int", "bigint", "decimal");

	final Map<String, TableInfo> schema;

	final List<TableUsage> usages = new ArrayList<>();

	/** CTE 이름 → 그 안에서 찾은 테이블과 SELECT */
	private final Map<String, Inner> named = new java.util.HashMap<>();

	private record Inner(PlainSelect select, List<TableUsage> usages) {
	}

	private final ConditionAnalyzer conditions = new ConditionAnalyzer(this);

	QueryShapeAnalyzer(Map<String, TableInfo> schema) {
		this.schema = schema;
	}

	static List<TableUsage> analyze(Select select, Map<String, TableInfo> schema) {
		QueryShapeAnalyzer analyzer = new QueryShapeAnalyzer(schema);
		analyzer.visit(select, List.of());
		return analyzer.usages;
	}

	void visit(Select select, List<TableUsage> outer) {
		if (select.getWithItemsList() != null) {
			select.getWithItemsList().forEach(with -> {
				int before = usages.size();
				visit(with.getSelect(), List.of());
				if (with.getSelect() instanceof ParenthesedSelect body && body.getSelect() instanceof PlainSelect plain) {
					named.put(clean(with.getAliasName()), new Inner(plain, List.copyOf(usages.subList(before, usages.size()))));
				}
			});
		}
		if (select instanceof ParenthesedSelect parenthesed) {
			visit(parenthesed.getSelect(), outer);
		}
		else if (select instanceof SetOperationList union) {
			union.getSelects().forEach(each -> visit(each, outer));
		}
		else if (select instanceof PlainSelect plain) {
			visitPlain(plain, outer);
		}
	}

	private void visitPlain(PlainSelect select, List<TableUsage> outer) {
		List<TableUsage> own = new ArrayList<>();
		int nested = usages.size();
		addSource(select.getFromItem(), own);
		if (select.getJoins() == null) {
			filteredOutside(select, List.copyOf(usages.subList(nested, usages.size())));
		}
		List<Join> joins = select.getJoins() == null ? List.of() : select.getJoins();
		List<List<TableUsage>> joined = new ArrayList<>();
		for (Join join : joins) {
			int before = own.size();
			addSource(join.getFromItem(), own);
			joined.add(List.copyOf(own.subList(before, own.size())));
		}

		// 안쪽 테이블을 먼저 찾아야 이름이 겹칠 때 SQL의 규칙과 같다
		List<TableUsage> scope = new ArrayList<>(own);
		scope.addAll(outer);

		for (int i = 0; i < joins.size(); i++) {
			Join join = joins.get(i);
			// 외부 조인의 ON은 반드시 남는 쪽의 행을 거르지 않는다
			List<TableUsage> filtered = join.isLeft() || join.isRight() ? optionalSide(join, own, joined.get(i)) : own;
			join.getOnExpressions().forEach(on -> conditions.condition(on, filtered, scope));
		}
		for (int i = 0; i < joins.size(); i++) {
			optionalSide(joins.get(i), own, joined.get(i)).forEach(usage -> usage.nullable = true);
		}
		joins.forEach(join -> join.getUsingColumns().forEach(column -> joinUsing(clean(column.getColumnName()), own)));
		conditions.condition(select.getWhere(), own, scope);
		if (select.getGroupBy() != null && select.getGroupBy().getGroupByExpressionList() != null) {
			for (Object item : select.getGroupBy().getGroupByExpressionList()) {
				Resolved column = resolve(item, scope);
				if (column != null) {
					column.usage().group.add(column.name());
				}
			}
		}
		sort(select.getOrderByElements(), scope);
		if (own.size() == 1 && joins.isEmpty() && select.getGroupBy() == null) {
			withoutGroupBy(select, own.getFirst(), scope);
		}
		references(select, own, scope);
		boolean aggregated = select.getGroupBy() != null || select.getSelectItems().stream()
			.anyMatch(item -> item.getExpression() instanceof Function function
					&& Set.of("COUNT", "SUM", "AVG", "MIN", "MAX").contains(function.getName().toUpperCase(Locale.ROOT)));
		own.forEach(usage -> usage.aggregated |= aggregated);

		for (SelectItem<?> item : select.getSelectItems()) {
			Expression value = item.getExpression() instanceof ExistsExpression exists ? exists.getRightExpression() : item.getExpression();
			if (value instanceof ParenthesedSelect scalar) {
				visit(scalar, scope);
			}
		}
	}

	/**
	 * 파생 테이블이나 CTE의 컬럼에 바깥에서 건 조건은 DB가 안쪽으로 내려 인덱스로 찾는다. 집계나 LIMIT가 없고,
	 * 윈도 함수가 모두 그 컬럼으로 나눌 때만 그렇다.
	 */
	private void filteredOutside(PlainSelect select, List<TableUsage> below) {
		Inner inner = select.getFromItem() instanceof ParenthesedSelect derived && derived.getSelect() instanceof PlainSelect body ? new Inner(body, below)
				: select.getFromItem() instanceof Table table ? named.get(clean(table.getName())) : null;
		if (inner == null || select.getWhere() == null || !(inner.select().getFromItem() instanceof Table from) || inner.select().getJoins() != null
				|| inner.select().getGroupBy() != null || inner.select().getLimit() != null || inner.select().getOffset() != null || inner.select().getFetch() != null) {
			return;
		}
		List<TableUsage> own = inner.usages().stream().filter(usage -> usage.alias.equals(RelationRule.alias(from))).limit(1).toList();
		for (Expression each : OrRule.split(select.getWhere(), false)) {
			if (!(each instanceof ComparisonOperator compared) || !(compared.getLeftExpression() instanceof Column outer)
					|| !Condition.isConstant(compared.getRightExpression())) {
				continue;
			}
			String name = clean(outer.getColumnName());
			inner.select().getSelectItems().stream()
				.filter(item -> item.getExpression() instanceof Column column
						&& name.equals(clean(item.getAlias() == null ? column.getColumnName() : item.getAlias().getName())))
				.map(item -> (Column) item.getExpression())
				.filter(column -> partitionedBy(inner.select(), column))
				.findFirst()
				.ifPresent(column -> conditions.condition(ConditionRewriter.parse(column + " " + compared.getStringExpression() + " " + compared.getRightExpression()), own, own));
		}
	}

	private static boolean partitionedBy(PlainSelect select, Column column) {
		return select.getSelectItems().stream().map(SelectItem::getExpression).filter(AnalyticExpression.class::isInstance).map(AnalyticExpression.class::cast)
			.allMatch(window -> window.getPartitionExpressionList() != null && window.getPartitionExpressionList().stream()
				.anyMatch(each -> each instanceof Column partition && clean(partition.getColumnName()).equals(clean(column.getColumnName()))));
	}

	/** 외부 조인에서 짝이 없을 때 NULL로 채워지는 테이블. 내부 조인이면 비어 있다. */
	private static List<TableUsage> optionalSide(Join join, List<TableUsage> own, List<TableUsage> joined) {
		if (join.isRight()) {
			return joined.isEmpty() ? List.of() : own.subList(0, own.indexOf(joined.getFirst()));
		}
		return join.isLeft() ? joined : List.of();
	}

	/** DISTINCT는 고른 컬럼으로 묶는 것과 같고, MIN과 MAX 하나는 그 컬럼으로 정렬해 한 행을 읽는 것과 같다. */
	private void withoutGroupBy(PlainSelect select, TableUsage usage, List<TableUsage> scope) {
		List<Expression> items = select.getSelectItems().stream().<Expression>map(SelectItem::getExpression).toList();
		if (select.getDistinct() != null && items.stream().allMatch(Column.class::isInstance)) {
			items.stream().map(item -> resolve(item, scope)).filter(Objects::nonNull).forEach(column -> column.usage().group.add(column.name()));
		}
		else if (items.stream().allMatch(item -> item instanceof Function function && function.getParameters() != null && function.getParameters().size() == 1
				&& Set.of("MIN", "MAX").contains(function.getName().toUpperCase(Locale.ROOT)))
				&& items.stream().map(item -> ((Function) item).getParameters().get(0).toString()).distinct().count() == 1) {
			Resolved column = resolve(((Function) items.getFirst()).getParameters().get(0), scope);
			if (column != null && column.usage() == usage) {
				usage.sort.add(new SortColumn(column.name(), false, ""));
				usage.extreme = true;
			}
		}
	}

	private void addSource(FromItem item, List<TableUsage> own) {
		if (item instanceof Table table) {
			String name = clean(table.getName());
			if (schema.containsKey(name)) {
				String alias = table.getAlias() == null ? name : clean(table.getAlias().getName());
				TableUsage usage = new TableUsage(alias, name);
				own.add(usage);
				usages.add(usage);
			}
		}
		else if (item instanceof ParenthesedSelect derived) {
			// LATERAL은 앞에 나온 테이블의 행마다 실행한다
			visit(derived, derived instanceof LateralSubSelect ? List.copyOf(own) : List.of());
		}
	}

	private void joinUsing(String column, List<TableUsage> own) {
		own.stream().filter(usage -> schema.get(usage.table).columns().containsKey(column)).forEach(usage -> usage.join.add(column));
	}

	private void sort(List<OrderByElement> elements, List<TableUsage> scope) {
		if (elements == null) {
			return;
		}
		List<SortColumn> columns = new ArrayList<>();
		TableUsage owner = null;
		for (OrderByElement element : elements) {
			Resolved column = resolve(element.getExpression(), scope);
			if (column == null || (owner != null && owner != column.usage())) {
				return;
			}
			owner = column.usage();
			columns.add(new SortColumn(column.name(), !element.isAsc(), nulls(element, column)));
		}
		if (owner != null) {
			owner.sort.addAll(columns);
		}
	}

	private String nulls(OrderByElement element, Resolved column) {
		OrderByElement.NullOrdering order = element.getNullOrdering();
		// PostgreSQL의 기본은 ASC NULLS LAST, DESC NULLS FIRST다
		boolean other = order != null && (order == OrderByElement.NullOrdering.NULLS_LAST) != element.isAsc();
		return !other || schema.get(column.usage().table).clustered() ? ""
				: order == OrderByElement.NullOrdering.NULLS_LAST ? " NULLS LAST" : " NULLS FIRST";
	}

	private void references(PlainSelect select, List<TableUsage> own, List<TableUsage> scope) {
		var collector = new ExpressionVisitorAdapter<Void>() {
			@Override
			public <S> Void visit(Column column, S context) {
				Resolved resolved = resolve(column, scope);
				if (resolved != null && resolved.usage().referenced != null) {
					resolved.usage().referenced.add(resolved.name());
				}
				return null;
			}
		};
		for (SelectItem<?> item : select.getSelectItems()) {
			Expression expression = item.getExpression();
			if (expression instanceof AllColumns || expression instanceof AllTableColumns) {
				own.forEach(usage -> usage.referenced = null);
			}
			else {
				expression.accept(collector, null);
			}
		}
		if (select.getWhere() != null) {
			select.getWhere().accept(collector, null);
		}
		// 조인 컬럼도 인덱스에 없으면 본문을 읽는다
		if (select.getJoins() != null) {
			select.getJoins().forEach(join -> {
				join.getOnExpressions().forEach(on -> on.accept(collector, null));
				join.getUsingColumns().forEach(column -> own.stream()
					.filter(usage -> usage.referenced != null && schema.get(usage.table).columns().containsKey(clean(column.getColumnName())))
					.forEach(usage -> usage.referenced.add(clean(column.getColumnName()))));
			});
		}
		if (select.getOrderByElements() != null) {
			select.getOrderByElements().forEach(element -> element.getExpression().accept(collector, null));
		}
		own.stream().filter(usage -> usage.referenced != null).forEach(usage -> usage.referenced.addAll(usage.group));
	}

	record Resolved(TableUsage usage, String name) {
	}

	Resolved resolve(Object expression, List<TableUsage> scope) {
		if (!(expression instanceof Column column)) {
			return null;
		}
		String name = clean(column.getColumnName());
		String qualifier = column.getTable() == null || column.getTable().getName() == null ? null
				: clean(column.getTable().getName());
		return scope.stream()
			.filter(usage -> qualifier == null || usage.alias.equals(qualifier))
			.filter(usage -> schema.get(usage.table).columns().containsKey(name))
			.findFirst()
			.map(usage -> new Resolved(usage, name))
			.orElse(null);
	}

	static boolean containsColumn(Expression expression) {
		boolean[] found = { false };
		expression.accept(new ExpressionVisitorAdapter<Void>() {
			@Override
			public <S> Void visit(Column column, S context) {
				found[0] = true;
				return null;
			}

			@Override
			public <S> Void visit(ParenthesedSelect select, S context) {
				found[0] = true;
				return null;
			}
		}, null);
		return found[0];
	}

	static String clean(String identifier) {
		return identifier.replace("`", "").toLowerCase(Locale.ROOT);
	}

}
