package com.querysentinel.advisor;

import com.querysentinel.advisor.TableUsage.SortColumn;
import com.querysentinel.measure.TableInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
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

/** 구문 트리에서 테이블별 조건, 조인, 정렬, 그룹 컬럼을 모은다. AND로 묶인 조건만 본다. */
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
		joins.forEach(join -> addSource(join.getFromItem(), own));

		// 안쪽 테이블을 먼저 찾아야 이름이 겹칠 때 SQL의 규칙과 같다
		List<TableUsage> scope = new ArrayList<>(own);
		scope.addAll(outer);

		joins.forEach(join -> join.getOnExpressions().forEach(on -> condition(on, own, scope)));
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
		references(select, own, scope);

		for (SelectItem<?> item : select.getSelectItems()) {
			if (item.getExpression() instanceof ParenthesedSelect scalar) {
				visit(scalar, scope);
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
				if (column != null && own.contains(column.usage())) {
					column.usage().equality.add(column.name());
				}
			}
			case GreaterThan e -> range(e.getLeftExpression(), e.getRightExpression(), own, scope);
			case GreaterThanEquals e -> range(e.getLeftExpression(), e.getRightExpression(), own, scope);
			case MinorThan e -> range(e.getLeftExpression(), e.getRightExpression(), own, scope);
			case MinorThanEquals e -> range(e.getLeftExpression(), e.getRightExpression(), own, scope);
			case Between between when !between.isNot() -> range(between.getLeftExpression(), null, own, scope);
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
			case ExistsExpression exists when exists.getRightExpression() instanceof Select subquery ->
				visit(subquery, scope);
			default -> {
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
				}
			}
			return;
		}
		Resolved column = left != null ? left : right;
		Expression value = left != null ? equals.getRightExpression() : equals.getLeftExpression();
		if (column != null && own.contains(column.usage()) && !containsColumn(value)) {
			column.usage().equality.add(column.name());
		}
	}

	private void range(Expression left, Expression right, List<TableUsage> own, List<TableUsage> scope) {
		Resolved column = resolve(left, scope);
		if (column == null) {
			column = resolve(right, scope);
		}
		if (column != null && own.contains(column.usage())) {
			column.usage().range.add(column.name());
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
