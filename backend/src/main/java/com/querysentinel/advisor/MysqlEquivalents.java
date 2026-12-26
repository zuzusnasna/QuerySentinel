package com.querysentinel.advisor;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.arithmetic.Addition;
import net.sf.jsqlparser.expression.operators.arithmetic.Subtraction;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Column;

/** MySQL에서 인덱스를 못 쓰는 조건을, 뜻이 똑같고 컬럼이 그대로 드러나는 조건으로 바꾼다. 바꿀 수 없으면 null이다. */
final class MysqlEquivalents {

	private static final Set<String> COMPARISONS = Set.of("<", "<=", ">", ">=", "=");
	/** 달과 해는 말일 때문에 옮기면 뜻이 달라질 수 있어 뺀다. */
	private static final String FIXED_UNIT = "SECOND|MINUTE|HOUR|DAY|WEEK";
	private static final String FIXED_INTERVAL = "(INTERVAL \\d+ (?:" + FIXED_UNIT + "))";
	private static final Pattern DATE_SHIFT = Pattern.compile(
			"DATE_(ADD|SUB)\\(([\\w.`]+), " + FIXED_INTERVAL + "\\)|([\\w.`]+) ([+-]) " + FIXED_INTERVAL, Pattern.CASE_INSENSITIVE);
	/** 특수 문자가 없는 접두사만 LIKE와 뜻이 같다. */
	private static final Pattern ANCHORED = Pattern.compile("\\^([A-Za-z0-9 -]+)");

	private MysqlEquivalents() {
	}

	/** 뜻이 같은 조건. 바꿀 것이 없으면 null */
	static String same(Expression where) {
		return switch (where) {
			case InExpression in -> dateList(in);
			case LikeExpression like -> anchoredRegex(like);
			case BinaryExpression comparison when bare(comparison) != null -> bare(comparison);
			case BinaryExpression comparison when week(comparison) != null -> week(comparison);
			case Between between -> bare(between);
			case BinaryExpression comparison -> comparison.getLeftExpression() instanceof Function ? elapsed(comparison, shifted(comparison)) : shifted(comparison);
			case null, default -> null;
		};
	}

	private static String shifted(BinaryExpression comparison) {
		Matcher shift = DATE_SHIFT.matcher(comparison.getLeftExpression().toString());
		if (!COMPARISONS.contains(comparison.getStringExpression()) || !shift.matches() || QueryShapeAnalyzer.containsColumn(comparison.getRightExpression())) {
			return null;
		}
		boolean function = shift.group(1) != null;
		boolean added = function ? "ADD".equalsIgnoreCase(shift.group(1)) : "+".equals(shift.group(5));
		return "%s %s %s %s %s".formatted(shift.group(function ? 2 : 4), comparison.getStringExpression(), comparison.getRightExpression(),
				added ? "-" : "+", shift.group(function ? 3 : 6));
	}

	/** TIMESTAMPDIFF는 단위보다 작은 나머지를 버리므로, 0 이상에서 {@code <= n}은 {@code < n + 1}과 같다. */
	private static String elapsed(BinaryExpression comparison, String shifted) {
		Function function = (Function) comparison.getLeftExpression();
		if (!"TIMESTAMPDIFF".equalsIgnoreCase(function.getName()) || function.getParameters().size() != 3
				|| !(comparison.getRightExpression() instanceof LongValue number)) {
			return shifted;
		}
		String unit = function.getParameters().get(0).toString().toUpperCase(Locale.ROOT);
		Expression from = function.getParameters().get(1);
		Expression to = function.getParameters().get(2);
		String operator = comparison.getStringExpression();
		boolean orEqualBelow = "<=".equals(operator) || ">".equals(operator);
		long count = number.getValue() + (orEqualBelow ? 1 : 0);
		if (!unit.matches(FIXED_UNIT) || "=".equals(operator) || !COMPARISONS.contains(operator) || count < 1) {
			return null;
		}
		boolean less = operator.startsWith("<");
		if (from instanceof Column && !QueryShapeAnalyzer.containsColumn(to)) {
			return "%s %s %s - INTERVAL %d %s".formatted(from, less ? ">" : "<=", to, count, unit);
		}
		return to instanceof Column && !QueryShapeAnalyzer.containsColumn(from)
				? "%s %s %s + INTERVAL %d %s".formatted(to, less ? "<" : ">=", from, count, unit) : null;
	}

	private static String anchoredRegex(LikeExpression like) {
		if (like.isNot() || !Set.of("REGEXP", "RLIKE").contains(like.getLikeKeyWord().name()) || !(like.getLeftExpression() instanceof Column)
				|| !(like.getRightExpression() instanceof StringValue pattern)) {
			return null;
		}
		Matcher prefix = ANCHORED.matcher(pattern.getValue());
		return prefix.matches() ? "%s LIKE '%s%%'".formatted(like.getLeftExpression(), prefix.group(1)) : null;
	}

	/** 이어지는 날은 한 범위로 묶는다. */
	private static String dateList(InExpression in) {
		if (in.isNot() || !(in.getLeftExpression() instanceof Function function) || !"DATE".equalsIgnoreCase(function.getName())
				|| !(function.getParameters().get(0) instanceof Column column) || !(in.getRightExpression() instanceof ParenthesedExpressionList<?> list)) {
			return null;
		}
		TreeSet<LocalDate> days = new TreeSet<>();
		try {
			for (Object each : list) {
				if (!(each instanceof StringValue text)) {
					return null;
				}
				days.add(LocalDate.parse(text.getValue()));
			}
		}
		catch (DateTimeParseException e) {
			return null;
		}
		List<String> ranges = new ArrayList<>();
		for (LocalDate day : days) {
			if (!days.contains(day.minusDays(1))) {
				LocalDate end = day.plusDays(1);
				while (days.contains(end)) {
					end = end.plusDays(1);
				}
				ranges.add("%s >= '%s' AND %s < '%s'".formatted(column, day, column, end));
			}
		}
		return ranges.stream().collect(Collectors.joining(" OR ", "(", ")"));
	}

	/** {@code 컬럼 - 기준 시각 + 숫자}로 정리한 식. columnSign은 컬럼이 없으면 0 */
	private static final class Sum {

		private String function;

		private Column column;

		private int columnSign;

		private Expression moment;

		private int momentSign;

		private long number;

	}

	/** UNIX_TIMESTAMP나 TO_DAYS로 바꾼 값의 비교. 해당하지 않으면 null */
	static String bare(BinaryExpression comparison) {
		return bare(comparison.getLeftExpression(), comparison.getStringExpression(), comparison.getRightExpression());
	}

	static String bare(Between between) {
		String from = between.isNot() ? null : bare(between.getLeftExpression(), ">=", between.getBetweenExpressionStart());
		String to = bare(between.getLeftExpression(), "<=", between.getBetweenExpressionEnd());
		return from == null || to == null ? null : from + " AND " + to;
	}

	/** {@code YEARWEEK(컬럼, 방식) = 202615}가 가리키는 7일. 방식 0, 2는 첫 일요일부터, 1, 3은 ISO 주차로 센다. */
	static String week(BinaryExpression comparison) {
		if (!"=".equals(comparison.getStringExpression()) || !(comparison.getLeftExpression() instanceof Function function)
				|| !"YEARWEEK".equalsIgnoreCase(function.getName()) || !(function.getParameters().get(0) instanceof Column column)
				|| !(comparison.getRightExpression() instanceof LongValue number)) {
			return null;
		}
		Object mode = function.getParameters().size() == 1 ? new LongValue(0) : function.getParameters().get(1);
		if (!(mode instanceof LongValue way) || way.getValue() < 0 || way.getValue() > 3 || number.getValue() < 100_001 || number.getValue() > 999_853) {
			return null;
		}
		boolean iso = way.getValue() % 2 == 1;
		int year = (int) (number.getValue() / 100);
		int week = (int) (number.getValue() % 100);
		LocalDate start = firstWeek(year, iso).plusWeeks(week - 1L);
		return week < 1 || !start.isBefore(firstWeek(year + 1, iso)) ? null
				: "%s >= '%s' AND %s < '%s'".formatted(column, start, column, start.plusDays(7));
	}

	private static LocalDate firstWeek(int year, boolean iso) {
		return iso ? LocalDate.of(year, 1, 4).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
				: LocalDate.of(year, 1, 1).with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY));
	}

	private static String bare(Expression left, String operator, Expression right) {
		Sum sum = new Sum();
		if (!Condition.FLIPPED.containsKey(operator) || !collect(left, 1, sum) || !collect(right, -1, sum) || sum.columnSign == 0
				|| sum.momentSign == sum.columnSign) {
			return null;
		}
		String same = sum.columnSign > 0 ? operator : Condition.FLIPPED.get(operator);
		long after = -sum.columnSign * sum.number;
		if ("UNIX_TIMESTAMP".equals(sum.function)) {
			String moment = sum.moment == null ? "FROM_UNIXTIME(" + after + ")" : TimeConditions.moved(sum.moment.toString(), after, "SECOND");
			return "%s %s %s".formatted(sum.column, same, moment);
		}
		if (sum.moment == null) {
			return null;
		}
		String day = TimeConditions.moved("DATE(" + sum.moment + ")", after, "DAY");
		String nextDay = TimeConditions.moved("DATE(" + sum.moment + ")", after + 1, "DAY");
		return switch (same) {
			case "=" -> "%s >= %s AND %s < %s".formatted(sum.column, day, sum.column, nextDay);
			case ">" -> "%s >= %s".formatted(sum.column, nextDay);
			case "<=" -> "%s < %s".formatted(sum.column, nextDay);
			default -> "%s %s %s".formatted(sum.column, same, day);
		};
	}

	private static boolean collect(Expression expression, int sign, Sum sum) {
		return switch (expression) {
			case ParenthesedExpressionList<?> group when group.size() == 1 -> collect(group.get(0), sign, sum);
			case Addition add -> collect(add.getLeftExpression(), sign, sum) && collect(add.getRightExpression(), sign, sum);
			case Subtraction subtract -> collect(subtract.getLeftExpression(), sign, sum) && collect(subtract.getRightExpression(), -sign, sum);
			case LongValue value -> {
				sum.number += sign * value.getValue();
				yield true;
			}
			case Function function -> collect(function, sign, sum);
			case null, default -> false;
		};
	}

	private static boolean collect(Function function, int sign, Sum sum) {
		String name = function.getName().toUpperCase(Locale.ROOT);
		List<?> parameters = function.getParameters() == null ? List.of() : function.getParameters();
		boolean now = parameters.isEmpty() && name.equals("UNIX_TIMESTAMP");
		if (!now && (parameters.size() != 1 || !Set.of("UNIX_TIMESTAMP", "TO_DAYS").contains(name)) || sum.function != null && !sum.function.equals(name)) {
			return false;
		}
		sum.function = name;
		Expression value = now ? new Function().withName("NOW") : (Expression) parameters.getFirst();
		if (value instanceof Column column && sum.columnSign == 0) {
			sum.column = column;
			sum.columnSign = sign;
			return true;
		}
		if (QueryShapeAnalyzer.containsColumn(value) || sum.momentSign != 0) {
			return false;
		}
		sum.moment = value;
		sum.momentSign = sign;
		return true;
	}

}
