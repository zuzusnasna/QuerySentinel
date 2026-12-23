package com.querysentinel.advisor;

import com.querysentinel.measure.TableInfo;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.CastExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.arithmetic.Addition;
import net.sf.jsqlparser.expression.operators.arithmetic.Subtraction;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.ComparisonOperator;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.GreaterThan;
import net.sf.jsqlparser.expression.operators.relational.GreaterThanEquals;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.MinorThan;
import net.sf.jsqlparser.expression.operators.relational.MinorThanEquals;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.select.PlainSelect;

/** 인덱스를 못 쓰게 만드는 WHERE 조건을 컬럼이 그대로 드러나는 조건으로 바꾼다. */
class ConditionRewriter {

	private static final Set<String> STRING_TYPES = Set.of("char", "varchar");

	private static final String NUMBER_TO_STRING = "문자열 컬럼과 숫자의 비교(암묵적 형변환)";

	private static final Set<String> INTEGER_TYPES = Set.of("tinyint", "smallint", "mediumint", "int", "bigint");

	private final Map<String, String> columnTypes;

	private final List<String> changes = new ArrayList<>();

	/** @param tables 이 SELECT의 FROM에 있는 테이블들 */
	ConditionRewriter(List<TableInfo> tables) {
		this.columnTypes = new HashMap<>();
		tables.forEach(table -> table.columns().forEach(columnTypes::putIfAbsent));
	}

	/** select의 WHERE를 직접 바꾸고, 바꾼 내용을 설명 목록으로 돌려준다. */
	List<String> rewrite(PlainSelect select) {
		if (select.getWhere() != null) {
			select.setWhere(rewrite(select.getWhere()));
		}
		return changes;
	}

	private Expression rewrite(Expression expression) {
		if (expression instanceof AndExpression and) {
			and.setLeftExpression(rewrite(and.getLeftExpression()));
			and.setRightExpression(rewrite(and.getRightExpression()));
			return and;
		}
		if (expression instanceof Between between && !between.isNot() && dateColumn(between.getLeftExpression()) != null) {
			LocalDate from = date(between.getBetweenExpressionStart());
			LocalDate to = date(between.getBetweenExpressionEnd());
			if (from != null && to != null) {
				return changed(expression, "DATE() 함수", dateRange(dateColumn(between.getLeftExpression()), from,
						to.plusDays(1)));
			}
		}
		if (expression instanceof ComparisonOperator comparison) {
			return rewriteComparison(comparison);
		}
		if (expression instanceof InExpression in && !in.isNot() && in.getLeftExpression() instanceof Column column
				&& STRING_TYPES.contains(typeOf(column)) && in.getRightExpression() instanceof ParenthesedExpressionList<?> values
				&& values.stream().allMatch(LongValue.class::isInstance)) {
			List<Expression> texts = values.stream().<Expression>map(value -> new StringValue(((LongValue) value).getStringValue())).toList();
			return changed(expression, NUMBER_TO_STRING, new InExpression(column, new ParenthesedExpressionList<>(texts)));
		}
		return expression;
	}

	private Expression rewriteComparison(ComparisonOperator comparison) {
		Expression left = comparison.getLeftExpression();
		Expression right = comparison.getRightExpression();
		if (comparison instanceof EqualsTo && !QueryShapeAnalyzer.containsColumn(left) && QueryShapeAnalyzer.containsColumn(right)) {
			int before = changes.size();
			Expression flipped = rewriteComparison(new EqualsTo(right, left));
			return changes.size() == before ? comparison : flipped;
		}

		Column dated = dateColumn(left);
		LocalDate day = date(right);
		if (dated != null && day != null) {
			return rewriteDate(comparison, dated, day);
		}
		if (dated != null && comparison instanceof EqualsTo && isToday(right)) {
			return changed(comparison, "DATE() 함수",
					parse(dated + " >= CURDATE() AND " + dated + " < CURDATE() + INTERVAL 1 DAY"));
		}
		Expression formatted = rewriteDateFormat(comparison);
		if (formatted != null) {
			return formatted;
		}
		if (left instanceof Function function && isTemporal(argument(function, "YEAR")) && right instanceof LongValue year
				&& comparison instanceof EqualsTo && year.getValue() >= 1000 && year.getValue() <= 9998) {
			LocalDate start = LocalDate.of((int) year.getValue(), 1, 1);
			return changed(comparison, "YEAR() 함수", dateRange(argument(function, "YEAR"), start, start.plusYears(1)));
		}
		if (comparison instanceof EqualsTo && left instanceof Column column && right instanceof LongValue number
				&& STRING_TYPES.contains(typeOf(column))) {
			return changed(comparison, NUMBER_TO_STRING,
					new EqualsTo(column, new StringValue(number.getStringValue())));
		}
		if (comparison instanceof EqualsTo && right instanceof LongValue number) {
			return rewriteArithmetic(comparison, left, number.getValue());
		}
		return comparison;
	}

	/** {@code DATE_FORMAT(컬럼, '%Y-%m') = '2026-03'}처럼 하루나 한 달을 고르는 비교. 다른 꼴이면 null */
	private Expression rewriteDateFormat(ComparisonOperator comparison) {
		if (!(comparison instanceof EqualsTo) || !(comparison.getLeftExpression() instanceof Function function)
				|| !"DATE_FORMAT".equalsIgnoreCase(function.getName()) || function.getParameters() == null
				|| function.getParameters().size() != 2 || !(function.getParameters().get(0) instanceof Column column)
				|| !isTemporal(column) || !(function.getParameters().get(1) instanceof StringValue format)
				|| !(comparison.getRightExpression() instanceof StringValue value)) {
			return null;
		}
		boolean month = format.getValue().equals("%Y-%m");
		LocalDate from = month ? date(new StringValue(value.getValue() + "-01"))
				: format.getValue().equals("%Y-%m-%d") ? date(value) : null;
		return from == null ? null
				: changed(comparison, "DATE_FORMAT() 함수", dateRange(column, from, month ? from.plusMonths(1) : from.plusDays(1)));
	}

	private static boolean isToday(Expression expression) {
		String text = expression.toString().toUpperCase(Locale.ROOT);
		return text.equals("CURDATE()") || text.equals("CURRENT_DATE()") || text.equals("CURRENT_DATE");
	}

	private static Expression parse(String condition) {
		try {
			return CCJSqlParserUtil.parseCondExpression(condition);
		}
		catch (JSQLParserException e) {
			throw new IllegalStateException(e);
		}
	}

	private Expression rewriteDate(ComparisonOperator comparison, Column column, LocalDate day) {
		Expression replaced = switch (comparison) {
			case EqualsTo e -> dateRange(column, day, day.plusDays(1));
			case GreaterThanEquals e -> new GreaterThanEquals(column, midnight(day));
			case GreaterThan e -> new GreaterThanEquals(column, midnight(day.plusDays(1)));
			case MinorThan e -> new MinorThan(column, midnight(day));
			case MinorThanEquals e -> new MinorThan(column, midnight(day.plusDays(1)));
			default -> null;
		};
		return replaced == null ? comparison : changed(comparison, "DATE() 함수", replaced);
	}

	private Expression rewriteArithmetic(ComparisonOperator comparison, Expression left, long value) {
		if (left instanceof Addition add && add.getLeftExpression() instanceof Column column
				&& add.getRightExpression() instanceof LongValue n && INTEGER_TYPES.contains(typeOf(column))) {
			return changed(comparison, "컬럼에 대한 산술 연산",
					new EqualsTo(column, new LongValue(Math.subtractExact(value, n.getValue()))));
		}
		if (left instanceof Subtraction sub && sub.getLeftExpression() instanceof Column column
				&& sub.getRightExpression() instanceof LongValue n && INTEGER_TYPES.contains(typeOf(column))) {
			return changed(comparison, "컬럼에 대한 산술 연산",
					new EqualsTo(column, new LongValue(Math.addExact(value, n.getValue()))));
		}
		return comparison;
	}

	private Expression changed(Expression before, String cause, Expression after) {
		changes.add(cause + " 때문에 인덱스를 쓸 수 없는 `" + before + "`를 `" + after + "`로 바꿉니다.");
		return after;
	}

	private Column dateColumn(Expression expression) {
		// created_at::date, CAST(created_at AS DATE)
		if (expression instanceof CastExpression cast && cast.getLeftExpression() instanceof Column column && isTemporal(column)
				&& cast.getColDataType() != null && cast.getColDataType().getDataType().equalsIgnoreCase("date")) {
			return column;
		}
		return expression instanceof Function function && isTemporal(argument(function, "DATE"))
				? argument(function, "DATE") : null;
	}

	private static Column argument(Function function, String name) {
		return name.equalsIgnoreCase(function.getName()) && function.getParameters() != null
				&& function.getParameters().size() == 1 && function.getParameters().get(0) instanceof Column column
						? column : null;
	}

	private boolean isTemporal(Column column) {
		return column != null && Set.of("date", "datetime", "timestamp").contains(typeOf(column));
	}

	private String typeOf(Column column) {
		return columnTypes.getOrDefault(QueryShapeAnalyzer.clean(column.getColumnName()), "");
	}

	private static LocalDate date(Expression expression) {
		try {
			return expression instanceof StringValue text ? LocalDate.parse(text.getValue()) : null;
		}
		catch (DateTimeParseException e) {
			return null;
		}
	}

	private static Expression dateRange(Column column, LocalDate from, LocalDate untilExclusive) {
		return new AndExpression(new GreaterThanEquals(column, midnight(from)),
				new MinorThan(column, midnight(untilExclusive)));
	}

	private static StringValue midnight(LocalDate day) {
		return new StringValue(day + " 00:00:00");
	}

}
