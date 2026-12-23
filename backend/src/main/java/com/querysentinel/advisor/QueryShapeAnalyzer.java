package com.querysentinel.advisor;

import com.querysentinel.advisor.TableUsage.SortColumn;
import com.querysentinel.measure.TableInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.NotExpression;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ExistsExpression;
import net.sf.jsqlparser.expression.operators.relational.GreaterThan;
import net.sf.jsqlparser.expression.operators.relational.GreaterThanEquals;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.MinorThan;
import net.sf.jsqlparser.expression.operators.relational.MinorThanEquals;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SetOperationList;

/** 구문 트리에서 테이블별 조건, 조인, 정렬, 그룹 컬럼을 모은다. OR는 모든 갈래에 조건이 있는 테이블만 따로 담는다. */
class QueryShapeAnalyzer {

	private final Map<String, TableInfo> schema;

	private final List<TableUsage> usages = new ArrayList<>();

	private QueryShapeAnalyzer(Map<String, TableInfo> schema) {
		this.schema = schema;
	}

	static List<TableUsage> analyze(Select select, Map<String, TableInfo> schema) {
		QueryShapeAnalyzer analyzer = new QueryShapeAnalyzer(schema);
		analyzer.visit(select, List.of());
		return analyzer.usages;
	}

	private void visit(Select select, List<TableUsage> outer) {
		if (select.getWithItemsList() != null) {
			select.getWithItemsList().forEach(with -> visit(with.getSelect(), List.of()));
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
		addSource(select.getFromItem(), own);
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
			join.getOnExpressions().forEach(on -> condition(on, filtered, scope));
		}
		for (int i = 0; i < joins.size(); i++) {
			optionalSide(joins.get(i), own, joined.get(i)).forEach(usage -> usage.nullable = true);
		}
		joins.forEach(join -> join.getUsingColumns().forEach(column -> joinUsing(clean(column.getColumnName()), own)));
		condition(select.getWhere(), own, scope);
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

		for (SelectItem<?> item : select.getSelectItems()) {
			if (item.getExpression() instanceof ParenthesedSelect scalar) {
				visit(scalar, scope);
			}
		}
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
		else if (items.size() == 1 && items.getFirst() instanceof Function function
				&& Set.of("MIN", "MAX").contains(function.getName().toUpperCase(Locale.ROOT)) && function.getParameters() != null) {
			Resolved column = resolve(function.getParameters().get(0), scope);
			if (column != null && column.usage() == usage) {
				usage.sort.add(new SortColumn(column.name(), false));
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
			visit(derived, List.of());
		}
	}

	private void joinUsing(String column, List<TableUsage> own) {
		own.stream().filter(usage -> schema.get(usage.table).columns().containsKey(column)).forEach(usage -> usage.join.add(column));
	}

	private void condition(Expression expression, List<TableUsage> own, List<TableUsage> scope) {
		switch (expression) {
			case null -> {
			}
			case AndExpression and -> {
				condition(and.getLeftExpression(), own, scope);
				condition(and.getRightExpression(), own, scope);
			}
			case ParenthesedExpressionList<?> group when group.size() == 1 -> condition(group.get(0), own, scope);
			case EqualsTo equals -> equality(equals, own, scope);
			case IsNullExpression isNull when !isNull.isNot() -> {
				Resolved column = resolve(isNull.getLeftExpression(), scope);
				// 외부 조인에서 짝이 없는 행을 고르는 IS NULL은 인덱스로 찾을 수 없다
				if (column != null && own.contains(column.usage()) && !column.usage().nullable) {
					column.usage().equality.add(column.name());
				}
			}
			case OrExpression or -> alternatives(or, own, scope);
			case GreaterThan e -> range(e.getLeftExpression(), e.getRightExpression(), own, scope);
			case GreaterThanEquals e -> range(e.getLeftExpression(), e.getRightExpression(), own, scope);
			case MinorThan e -> range(e.getLeftExpression(), e.getRightExpression(), own, scope);
			case MinorThanEquals e -> range(e.getLeftExpression(), e.getRightExpression(), own, scope);
			case Between between when !between.isNot() && !containsColumn(between.getBetweenExpressionStart())
					&& !containsColumn(between.getBetweenExpressionEnd()) ->
				range(between.getLeftExpression(), null, own, scope);
			case LikeExpression like when !like.isNot() && isPrefixPattern(like.getRightExpression()) ->
				range(like.getLeftExpression(), null, own, scope);
			case InExpression in -> {
				if (in.getRightExpression() instanceof Select subquery) {
					visit(subquery, scope);
				}
				else if (!in.isNot()) {
					// IN 목록은 여러 지점을 찾으므로 뒤 컬럼의 정렬에 쓸 수 없다. 범위로 다룬다
					range(in.getLeftExpression(), null, own, scope);
				}
			}
			case ExistsExpression exists when exists.getRightExpression() instanceof Select subquery -> {
				int before = usages.size();
				visit(subquery, scope);
				// 범위로 먼저 좁혀 모아 두는 편이, 바깥 행마다 찾는 것보다 적게 읽는다
				usages.subList(before, usages.size())
					.stream()
					.filter(usage -> usage.equality.isEmpty() && !usage.range.isEmpty())
					.forEach(usage -> usage.correlated = false);
			}
			case NotExpression not when not.getExpression() instanceof ExistsExpression -> condition(not.getExpression(), own, scope);
			default -> {
			}
		}
	}

	private void alternatives(OrExpression or, List<TableUsage> own, List<TableUsage> scope) {
		List<List<TableUsage>> branches = new ArrayList<>();
		for (Expression branch : OrRule.split(or, true)) {
			List<TableUsage> copies = own.stream().map(usage -> {
				TableUsage copy = new TableUsage(usage.alias, usage.table);
				copy.nullable = usage.nullable;
				return copy;
			}).toList();
			List<TableUsage> visible = scope.stream().map(usage -> own.contains(usage) ? copies.get(own.indexOf(usage)) : usage).toList();
			new QueryShapeAnalyzer(schema).condition(branch, copies, visible);
			branches.add(copies);
		}
		for (int i = 0; i < own.size(); i++) {
			int table = i;
			List<TableUsage> each = branches.stream().map(copies -> copies.get(table)).toList();
			if (!each.stream().allMatch(TableUsage::hasFilter)) {
				continue;
			}
			if (each.stream().map(TableUsage::leading).distinct().count() == 1) {
				// 같은 컬럼끼리의 OR는 IN 목록과 같다
				own.get(i).range.add(each.getFirst().leading());
			}
			else {
				own.get(i).ors.add(each);
			}
		}
	}

	private void equality(EqualsTo equals, List<TableUsage> own, List<TableUsage> scope) {
		Resolved left = resolve(equals.getLeftExpression(), scope);
		Resolved right = resolve(equals.getRightExpression(), scope);
		if (left != null && right != null) {
			for (Resolved side : List.of(left, right)) {
				if (left.usage() != right.usage() && own.contains(side.usage())) {
					side.usage().join.add(side.name());
					side.usage().correlated |= !own.contains(side == left ? right.usage() : left.usage());
				}
			}
			return;
		}
		Resolved column = left != null ? left : right;
		Expression value = left != null ? equals.getRightExpression() : equals.getLeftExpression();
		visitSubquery(value, scope);
		if (column != null && own.contains(column.usage()) && !containsColumn(value)) {
			column.usage().equality.add(column.name());
		}
	}

	private void range(Expression left, Expression right, List<TableUsage> own, List<TableUsage> scope) {
		Resolved column = resolve(left, scope);
		Expression value = column == null ? left : right;
		if (column == null) {
			column = resolve(right, scope);
		}
		visitSubquery(value, scope);
		// 다른 컬럼과 비교하면 찾을 범위가 정해지지 않는다
		if (column != null && own.contains(column.usage()) && (value == null || !containsColumn(value))) {
			column.usage().range.add(column.name());
		}
	}

	private void visitSubquery(Expression value, List<TableUsage> scope) {
		if (value instanceof Select subquery) {
			visit(subquery, scope);
		}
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
			columns.add(new SortColumn(column.name(), !element.isAsc()));
		}
		if (owner != null) {
			owner.sort.addAll(columns);
		}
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
		if (select.getOrderByElements() != null) {
			select.getOrderByElements().forEach(element -> element.getExpression().accept(collector, null));
		}
		own.stream().filter(usage -> usage.referenced != null).forEach(usage -> usage.referenced.addAll(usage.group));
	}

	private record Resolved(TableUsage usage, String name) {
	}

	private Resolved resolve(Object expression, List<TableUsage> scope) {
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

	private static boolean isPrefixPattern(Expression pattern) {
		return pattern instanceof StringValue text && !text.getValue().startsWith("%")
				&& !text.getValue().startsWith("_");
	}

	static String clean(String identifier) {
		return identifier.replace("`", "").toLowerCase(Locale.ROOT);
	}

}
