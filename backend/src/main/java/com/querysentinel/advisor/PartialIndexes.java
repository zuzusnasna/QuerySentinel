package com.querysentinel.advisor;

import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.TableInfo;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.ComparisonOperator;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;

/**
 * PostgreSQL의 부분 인덱스는 쿼리의 조건이 인덱스의 조건을 포함할 때만 쓸 수 있다. 쓸 수 있으면 조건의 컬럼까지 가진 보통
 * 인덱스로 바꾸고, 쓸 수 없으면 뺀다.
 */
final class PartialIndexes {

	private PartialIndexes() {
	}

	static Map<String, TableInfo> resolve(Select select, Map<String, TableInfo> schema) {
		if (schema.values().stream().noneMatch(table -> table.indexes().stream().anyMatch(IndexInfo::isPartial))) {
			return schema;
		}
		Map<String, Set<String>> conditions = conditions(select);
		Map<String, TableInfo> resolved = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
		schema.forEach((name, table) -> {
			Set<String> asked = conditions.getOrDefault(name.toLowerCase(Locale.ROOT), Set.of());
			List<IndexInfo> usable = table.indexes().stream().map(index -> usable(index, asked)).filter(index -> index != null).toList();
			resolved.put(name, new TableInfo(table.name(), table.estimatedRows(), table.columns(), usable, table.generated(), table.clustered(), table.ignoringCase()));
		});
		return resolved;
	}

	private static IndexInfo usable(IndexInfo index, Set<String> asked) {
		if (!index.isPartial()) {
			return index;
		}
		Expression predicate;
		try {
			predicate = CCJSqlParserUtil.parseCondExpression(index.partial().replaceAll("::[a-z ]+(\\(\\d+\\))?(\\[])?", " "));
		}
		catch (JSQLParserException e) {
			return null;
		}
		Set<String> columns = new LinkedHashSet<>();
		for (Expression each : parts(predicate)) {
			// 첫 컬럼으로 찾는 조건은 NULL을 찾지 않으므로, 이 인덱스로 찾을 수 있으면 IS NOT NULL은 저절로 맞는다
			if (!asked.contains(text(each)) && !text(each).equals(index.columns().getFirst() + " is not null")) {
				return null;
			}
			// 값이 하나로 정해지는 조건은 그 컬럼으로 시작하는 인덱스와 같다
			Expression side = each instanceof EqualsTo equal ? plain(equal.getLeftExpression())
					: each instanceof IsNullExpression isNull && !isNull.isNot() ? plain(isNull.getLeftExpression()) : each;
			if (side instanceof Column column) {
				columns.add(QueryShapeAnalyzer.clean(column.getColumnName()));
			}
		}
		columns.addAll(index.columns());
		return new IndexInfo(index.table(), index.name(), false, List.copyOf(columns));
	}

	/** 테이블 이름 → 그 테이블을 읽는 모든 곳에 있는 조건 */
	private static Map<String, Set<String>> conditions(Select select) {
		Map<String, Set<String>> found = new HashMap<>();
		for (PlainSelect plain : ConditionScan.of(select).selects) {
			List<FromItem> sources = new ArrayList<>();
			List<Expression> conditions = new ArrayList<>(parts(plain.getWhere()));
			sources.add(plain.getFromItem());
			if (plain.getJoins() != null) {
				for (Join join : plain.getJoins()) {
					sources.add(join.getFromItem());
					if (!join.isOuter()) {
						join.getOnExpressions().forEach(on -> conditions.addAll(parts(on)));
					}
				}
			}
			for (FromItem source : sources) {
				if (source instanceof Table table) {
					String alias = QueryShapeAnalyzer.clean(table.getAlias() == null ? table.getName() : table.getAlias().getName());
					Set<String> own = new LinkedHashSet<>();
					conditions.forEach(each -> add(own, each, alias, sources.size() == 1));
					found.merge(QueryShapeAnalyzer.clean(table.getName()), own, (one, other) -> {
						one.retainAll(other);
						return one;
					});
				}
			}
		}
		return found;
	}

	private static void add(Set<String> own, Expression condition, String alias, boolean alone) {
		Expression left = switch (condition) {
			case Column column -> column;
			case ComparisonOperator comparison -> plain(comparison.getLeftExpression());
			case IsNullExpression isNull -> plain(isNull.getLeftExpression());
			case InExpression in -> plain(in.getLeftExpression());
			case Between between -> plain(between.getLeftExpression());
			default -> null;
		};
		if (!(left instanceof Column column)) {
			return;
		}
		String qualifier = column.getTable() == null ? null : column.getTable().getName();
		if (qualifier == null ? !alone : !QueryShapeAnalyzer.clean(qualifier).equals(alias)) {
			return;
		}
		own.add(text(condition));
		if (!(condition instanceof IsNullExpression)) {
			own.add(QueryShapeAnalyzer.clean(column.getColumnName()) + " is not null");
		}
	}

	/** 별칭, 따옴표, 괄호를 뺀 조건. 값의 대소문자는 그대로 둔다. */
	private static String text(Expression condition) {
		return switch (condition) {
			case Column column -> name(column) + " = true";
			case IsNullExpression isNull -> name(plain(isNull.getLeftExpression())) + (isNull.isNot() ? " is not null" : " is null");
			case EqualsTo equal when List.of("true", "1").contains(plain(equal.getRightExpression()).toString().toLowerCase(Locale.ROOT)) ->
				name(plain(equal.getLeftExpression())) + " = true";
			case ComparisonOperator comparison -> name(plain(comparison.getLeftExpression())) + " " + comparison.getStringExpression()
					+ " " + plain(comparison.getRightExpression());
			default -> condition.toString();
		};
	}

	private static String name(Expression expression) {
		return expression instanceof Column column ? QueryShapeAnalyzer.clean(column.getColumnName()) : expression.toString();
	}

	private static List<Expression> parts(Expression expression) {
		Expression plain = plain(expression);
		if (plain == null) {
			return List.of();
		}
		if (plain instanceof AndExpression and) {
			List<Expression> parts = new ArrayList<>(parts(and.getLeftExpression()));
			parts.addAll(parts(and.getRightExpression()));
			return parts;
		}
		return List.of(plain);
	}

	private static Expression plain(Expression expression) {
		return expression instanceof ParenthesedExpressionList<?> group && group.size() == 1 ? plain(group.get(0)) : expression;
	}

}
