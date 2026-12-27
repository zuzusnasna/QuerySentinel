package com.querysentinel.advisor;

import com.querysentinel.measure.TableInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.SignedExpression;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.TranscodingFunction;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Column;

/**
 * 비교 하나. 컬럼이 있는 쪽을 왼쪽에 둔다.
 * @param operator {@code = < <= > >=} 중 하나
 */
record Condition(Expression left, String operator, Expression right, Columns columns) {

	private static final Pattern CONVERT = Pattern.compile("(?i)CONVERT\\(\\s*([\\w.`]+)\\s*,\\s*(\\w+)\\s*\\)");

	static final Map<String, String> FLIPPED = Map.of("<", ">", "<=", ">=", ">", "<", ">=", "<=", "=", "=");

	/** @param tables 이 SELECT의 FROM에 있는 테이블들. 별칭(소문자) → 테이블 */
	/** @param schema 서브쿼리의 테이블까지 담은 전체. 테이블 이름 → 테이블 */
	record Columns(Map<String, TableInfo> tables, Map<String, TableInfo> schema, Map<String, TableInfo> outer) {

		Columns(Map<String, TableInfo> tables) {
			this(tables, tables, Map.of());
		}

		Columns(Map<String, TableInfo> tables, Map<String, TableInfo> schema) {
			this(tables, schema, Map.of());
		}

		private static final Set<String> TEXTS = Set.of("char", "varchar", "tinytext", "text", "mediumtext", "longtext");

		private static final Set<String> INTEGERS = Set.of("smallint", "mediumint", "int", "bigint");

		private static final Set<String> TIMES = Set.of("date", "datetime", "timestamp");

		boolean isPostgres() {
			return tables.values().stream().anyMatch(table -> !table.clustered());
		}

		/** 어느 테이블의 컬럼인지 정할 수 없으면 null */
		TableInfo table(Column column) {
			String name = QueryShapeAnalyzer.clean(column.getColumnName());
			String qualifier = column.getTable() == null || column.getTable().getName() == null ? null : QueryShapeAnalyzer.clean(column.getTable().getName());
			// 상관 서브쿼리가 별칭을 붙여 부른 바깥 테이블. 별칭 없는 이름은 안쪽에서만 찾는다
			Map<String, TableInfo> scope = qualifier == null || tables.containsKey(qualifier) ? tables : outer;
			List<TableInfo> found = scope.entrySet().stream().filter(table -> qualifier == null || table.getKey().equals(qualifier))
				.map(Map.Entry::getValue).filter(table -> table.columns().containsKey(name)).toList();
			return found.size() == 1 ? found.getFirst() : null;
		}

		String type(Expression column) {
			TableInfo table = column instanceof Column each ? table(each) : null;
			return table == null ? "" : table.columns().get(QueryShapeAnalyzer.clean(((Column) column).getColumnName()));
		}

		boolean isText(Expression column) {
			return TEXTS.contains(type(column));
		}

		/** PostgreSQL의 boolean도 tinyint로 읽으므로, 거기서는 숫자로 보지 않는다. */
		boolean isInteger(Expression column) {
			return INTEGERS.contains(type(column)) || !isPostgres() && "tinyint".equals(type(column));
		}

		boolean isTime(Expression column) {
			return TIMES.contains(type(column));
		}

		/** 비교할 때 대소문자를 가리지 않는 컬럼 */
		boolean ignoresCase(Expression column) {
			return column instanceof Column each && table(each) != null && table(each).ignoringCase().contains(QueryShapeAnalyzer.clean(each.getColumnName()));
		}

	}

	Condition with(Expression left, String operator, Expression right) {
		return new Condition(plain(left), operator, plain(right), columns);
	}

	boolean isEquality() {
		return operator.equals("=");
	}

	/** 왼쪽이 이 이름의 함수이고 인자가 이만큼이면 그 인자들. 아니면 빈 목록 */
	List<Expression> arguments(String name, int count) {
		return arguments(left, name, count);
	}

	static List<Expression> arguments(Expression expression, String name, int count) {
		if (!(expression instanceof Function function) || function.getParameters() == null || function.getParameters().size() != count
				|| !name.equalsIgnoreCase(function.getName())) {
			return List.of();
		}
		List<Expression> arguments = new ArrayList<>();
		function.getParameters().forEach(each -> arguments.add(plain(each)));
		return arguments;
	}

	Long number() {
		return number(right);
	}

	String text() {
		return text(right);
	}

	static Long number(Expression expression) {
		if (expression instanceof SignedExpression signed && signed.getSign() == '-' && signed.getExpression() instanceof LongValue value) {
			return number(value) == null ? null : Long.valueOf(-number(value));
		}
		// 계산하다 넘치지 않는 크기만 다룬다
		return expression instanceof LongValue value && value.getStringValue().matches("\\d{1,12}") ? Long.valueOf(value.getValue()) : null;
	}

	static String text(Expression expression) {
		return expression instanceof StringValue value && value.getPrefix() == null ? value.getValue() : null;
	}

	static boolean isConstant(Expression expression) {
		return number(expression) != null || text(expression) != null;
	}

	/** 다른 컬럼이나 서브쿼리 없이 한 번만 계산하면 되는 값인지 */
	static boolean isFixed(Expression expression) {
		return !QueryShapeAnalyzer.containsColumn(expression) && !expression.toString().toUpperCase().matches("(?s).*(\\bSELECT\\b|\\bRAND(OM)?\\(|\\bSYSDATE\\(|\\bUUID\\(|CLOCK_TIMESTAMP|\\?).*");
	}

	/** 식에 나오는 컬럼. 서로 다른 컬럼이 있거나 하나도 없으면 null */
	static Column onlyColumn(Expression expression) {
		List<Column> found = new ArrayList<>();
		expression.accept(new ExpressionVisitorAdapter<Void>() {
			@Override
			public <S> Void visit(Column column, S context) {
				// TIMESTAMPDIFF(MINUTE, ...)의 단위도 컬럼으로 읽힌다
				if (!column.toString().matches("SECOND|MINUTE|HOUR|DAY|WEEK|MONTH|YEAR")) {
					found.add(column);
				}
				return null;
			}
		}, null);
		return found.stream().map(Column::toString).distinct().count() == 1 ? found.getFirst() : null;
	}

	/** {@code CONVERT(x, DATE)}의 x. 파서는 앞의 것을 자료형으로 읽는다. 다른 꼴이면 null */
	static Expression converted(Expression expression, String type) {
		Matcher convert = CONVERT.matcher(expression.toString());
		return expression instanceof TranscodingFunction && convert.matches() && convert.group(2).equalsIgnoreCase(type) ? ConditionRewriter.parse(convert.group(1) + " IS NULL")
				instanceof IsNullExpression column ? column.getLeftExpression() : null : null;
	}

	/** AND로 묶인 조건을 괄호를 벗겨 왼쪽부터 돌려준다. 조건이 없으면 비어 있다. */
	static List<Expression> conjuncts(Expression where) {
		return OrRule.split(where, false).stream().map(Condition::plain).toList();
	}

	static Expression plain(Expression expression) {
		return expression instanceof ParenthesedExpressionList<?> group && group.size() == 1 ? plain(group.get(0)) : expression;
	}

}
