package com.querysentinel.advisor;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.querysentinel.measure.TableInfo;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.CastExpression;
import net.sf.jsqlparser.expression.DateTimeLiteralExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExtractExpression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.IntervalExpression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.arithmetic.Addition;
import net.sf.jsqlparser.expression.operators.arithmetic.Division;
import net.sf.jsqlparser.expression.operators.arithmetic.Subtraction;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Column;

/** PostgreSQL의 날짜 함수와 형변환으로 감싼 조건을, 컬럼이 그대로 드러나는 같은 뜻의 조건으로 바꿔 알려 준다. */
final class LlmPostgresHints {

	private static final Map<String, String> FLIPPED = Map.of("<", ">", "<=", ">=", ">", "<", ">=", "<=");

	private static final Set<String> INTEGERS = Set.of("smallint", "int", "bigint");

	private static final Pattern CONSTANT = Pattern.compile("(?i)(?:DATE |TIMESTAMP )?'(\\d{4}-\\d{2}-\\d{2})(?: (\\d{2}:\\d{2}:\\d{2}))?'(?:::(?:date|timestamp))?");

	/** 달과 해는 말일 때문에 옮기면 뜻이 달라질 수 있어 뺀다. */
	private static final Pattern FIXED_INTERVAL = Pattern.compile("(?i)INTERVAL '\\d+ (?:second|minute|hour|day|week)s?'");

	private static final Pattern TODAY = Pattern.compile("(?i)CURRENT_DATE(?: [+-] \\d+)?");

	/** 글자 순서와 시간 순서가 같은 to_char 형식 */
	private static final Map<String, String> FORMATS = Map.of("YYYY", "year", "YYYY-MM", "month", "YYYYMM", "month", "YYYY-MM-DD", "day",
			"YYYYMMDD", "day", "YYYY-MM-DD HH24", "hour", "YYYYMMDDHH24", "hour");

	private LlmPostgresHints() {
	}

	/** 묶은 구간 하나. 끝은 들어가지 않는다. */
	private record Period(Column column, String start, String end) {
	}

	static void add(Expression where, Map<String, TableInfo> schema, Set<String> hints) {
		if (where instanceof AndExpression and) {
			add(and.getLeftExpression(), schema, hints);
			add(and.getRightExpression(), schema, hints);
		}
		else if (where instanceof ParenthesedExpressionList<?> group && group.size() == 1) {
			add(group.get(0), schema, hints);
		}
		else if (same(where, schema) instanceof String same) {
			hints.add(LlmExactHints.sentence(where, same, "date"));
		}
	}

	/** 뜻이 같은 조건. 바꿀 것이 없으면 null */
	static String same(Expression where, Map<String, TableInfo> schema) {
		if (where instanceof Between between && !between.isNot()) {
			Period from = period(between.getLeftExpression(), between.getBetweenExpressionStart(), schema);
			Period to = period(between.getLeftExpression(), between.getBetweenExpressionEnd(), schema);
			return from == null || to == null ? null : "%s >= %s AND %s < %s".formatted(from.column(), from.start(), to.column(), to.end());
		}
		if (!(where instanceof BinaryExpression comparison)) {
			return null;
		}
		String operator = comparison.getStringExpression();
		Expression left = plain(comparison.getLeftExpression());
		Expression right = plain(comparison.getRightExpression());
		Period period = period(left, right, schema);
		if (period != null) {
			return switch (operator) {
				case "=" -> "%s >= %s AND %s < %s".formatted(period.column(), period.start(), period.column(), period.end());
				case ">" -> period.column() + " >= " + period.end();
				case ">=" -> period.column() + " >= " + period.start();
				case "<" -> period.column() + " < " + period.start();
				case "<=" -> period.column() + " < " + period.end();
				default -> null;
			};
		}
		if ("=".equals(operator) && left instanceof CastExpression cast && cast.getLeftExpression() instanceof Column column
				&& cast.getColDataType().getDataType().matches("(?i)text|varchar|character varying") && INTEGERS.contains(type(column, schema))
				&& right instanceof StringValue text && text.getValue().matches("0|[1-9]\\d{0,8}")) {
			return column + " = " + text.getValue();
		}
		return FLIPPED.containsKey(operator) ? moved(left, operator, right, schema) : null;
	}

	/** 컬럼에 더하거나 뺀 시간을 반대쪽으로 옮긴다. */
	private static String moved(Expression left, String operator, Expression right, Map<String, TableInfo> schema) {
		Long unit = left instanceof Division division && division.getRightExpression() instanceof LongValue by ? by.getValue() : null;
		Expression epoch = unit == null ? left : plain(((Division) left).getLeftExpression());
		if (epoch instanceof ExtractExpression extract && "epoch".equalsIgnoreCase(extract.getName()) && right instanceof LongValue count) {
			return elapsed(plain(extract.getExpression()), operator, "INTERVAL '" + count.getValue() * (unit == null ? 1 : unit) + " seconds'", schema);
		}
		if (left instanceof BinaryExpression shift && (shift instanceof Addition || shift instanceof Subtraction)
				&& plain(shift.getLeftExpression()) instanceof Column column && amount(shift.getRightExpression(), type(column, schema)) instanceof String amount
				&& !QueryShapeAnalyzer.containsColumn(right)) {
			return "%s %s %s".formatted(column, operator, shifted(column, right, shift instanceof Addition ? "-" : "+", amount, schema));
		}
		return amount(right, "date") instanceof String amount ? elapsed(left, operator, amount, schema) : null;
	}

	/** {@code 기준 시각 - 컬럼}이나 {@code 컬럼 - 기준 시각}을 길이와 비교하는 식 */
	private static String elapsed(Expression difference, String operator, String amount, Map<String, TableInfo> schema) {
		if (!(difference instanceof Subtraction subtract)) {
			return null;
		}
		Expression from = plain(subtract.getLeftExpression());
		Expression to = plain(subtract.getRightExpression());
		boolean past = to instanceof Column;
		Expression moment = past ? from : to;
		if (!((past ? to : from) instanceof Column column) || QueryShapeAnalyzer.containsColumn(moment)
				// 날짜끼리 빼면 정수, 시각이 있으면 interval이다
				|| "date".equals(type(column, schema)) == amount.startsWith("INTERVAL") || !isTime(column, schema)) {
			return null;
		}
		return "%s %s %s".formatted(column, past ? FLIPPED.get(operator) : operator, shifted(column, moment, past ? "-" : "+", amount, schema));
	}

	private static String amount(Expression expression, String type) {
		if (expression instanceof IntervalExpression interval && FIXED_INTERVAL.matcher(interval.toString()).matches()) {
			return interval.toString();
		}
		return expression instanceof LongValue days && "date".equals(type) ? days.toString() : null;
	}

	/** 상수에 시간을 더하고 빼는 것은 계산해 준다. 모델은 계산을 틀리거나 TIMESTAMP를 빠뜨린다. */
	private static String shifted(Column column, Expression moment, String sign, String amount, Map<String, TableInfo> schema) {
		Matcher constant = CONSTANT.matcher(moment.toString());
		if (constant.matches()) {
			String[] length = amount.replaceAll("(?i)INTERVAL|'", "").strip().split(" ");
			ChronoUnit unit = length.length == 1 ? ChronoUnit.DAYS : ChronoUnit.valueOf(length[1].toUpperCase(Locale.ROOT).replaceFirst("S?$", "S"));
			try {
				String day = constant.group(1);
				LocalDateTime time = (constant.group(2) == null ? LocalDate.parse(day).atStartOfDay() : LocalDateTime.parse(day + "T" + constant.group(2)))
					.plus(Long.parseLong(sign + length[0]), unit);
				// 날짜 컬럼과 비교하는 글자는 날짜로 읽혀 시각이 사라진다
				if (!"date".equals(type(column, schema)) || time.toLocalTime().equals(LocalTime.MIDNIGHT)) {
					return text(time);
				}
			}
			catch (DateTimeException | ArithmeticException | NumberFormatException e) {
				return null;
			}
		}
		return moment(moment) + " " + sign + " " + amount;
	}

	/** 따옴표만 있는 값에서 interval을 빼면 PostgreSQL은 그 값도 interval로 읽는다. */
	private static String moment(Expression expression) {
		return expression instanceof StringValue ? "TIMESTAMP " + expression : expression instanceof BinaryExpression ? "(" + expression + ")" : expression.toString();
	}

	private static Period period(Expression left, Expression right, Map<String, TableInfo> schema) {
		if (left instanceof ExtractExpression extract && "year".equalsIgnoreCase(extract.getName()) && plain(extract.getExpression()) instanceof Column column) {
			return year(column, right, schema);
		}
		if (left instanceof CastExpression cast && cast.getLeftExpression() instanceof Column column && "date".equalsIgnoreCase(cast.getColDataType().getDataType())) {
			return trunc(column, "day", right, schema);
		}
		if (!(left instanceof Function function) || function.getParameters() == null) {
			return null;
		}
		String name = function.getName().toLowerCase(Locale.ROOT);
		if (name.equals("date") && function.getParameters().size() == 1 && function.getParameters().get(0) instanceof Column column) {
			return trunc(column, "day", right, schema);
		}
		if (function.getParameters().size() != 2) {
			return null;
		}
		if (name.equals("to_char") && function.getParameters().get(0) instanceof Column column && function.getParameters().get(1) instanceof StringValue format
				&& FORMATS.containsKey(format.getValue()) && right instanceof StringValue text) {
			String digits = text.getValue().replaceAll("\\D", "");
			// 자릿수가 다르면 같은 구간이 아니다
			return text.getValue().length() != format.getValue().replace("HH24", "HH").length() || digits.length() < 4 ? null
					: literal(column, FORMATS.get(format.getValue()), digits + "0101".substring(Math.min(4, digits.length() - 4)), schema);
		}
		if (!(function.getParameters().get(0) instanceof StringValue unit) || !(function.getParameters().get(1) instanceof Column column)) {
			return null;
		}
		return switch (name) {
			case "date_trunc" -> trunc(column, unit.getValue().toLowerCase(Locale.ROOT), right, schema);
			case "date_part" -> "year".equalsIgnoreCase(unit.getValue()) ? year(column, right, schema) : null;
			default -> null;
		};
	}

	private static Period year(Column column, Expression right, Map<String, TableInfo> schema) {
		return right instanceof LongValue year && year.getValue() >= 1000 && year.getValue() <= 9998 ? literal(column, "year", year.getValue() + "0101", schema) : null;
	}

	/** @param compact {@code yyyyMMdd}나 {@code yyyyMMddHH} */
	private static Period literal(Column column, String unit, String compact, Map<String, TableInfo> schema) {
		try {
			LocalDateTime start = LocalDate.parse(compact.substring(0, 8), DateTimeFormatter.BASIC_ISO_DATE)
				.atTime(compact.length() > 8 ? Integer.parseInt(compact.substring(8)) : 0, 0);
			return period(column, unit, start, schema);
		}
		catch (RuntimeException e) {
			return null;
		}
	}

	private static Period trunc(Column column, String unit, Expression right, Map<String, TableInfo> schema) {
		String now = right.toString();
		if (unit.equals("day") && TODAY.matcher(now).matches()
				|| right instanceof Function function && "date_trunc".equalsIgnoreCase(function.getName()) && !QueryShapeAnalyzer.containsColumn(right)
						&& function.getParameters().get(0) instanceof StringValue other && other.getValue().equalsIgnoreCase(unit)) {
			return isTime(column, schema) && next(unit) != null
					? new Period(column, now, now + (unit.equals("quarter") ? " + INTERVAL '3 months'" : " + INTERVAL '1 " + unit + "'")) : null;
		}
		String text = switch (right) {
			case StringValue value -> value.getValue();
			case DateTimeLiteralExpression value -> value.getValue().replace("'", "");
			case CastExpression cast when cast.getLeftExpression() instanceof StringValue value && cast.getColDataType().getDataType().matches("(?i)date|timestamp.*") -> value.getValue();
			default -> "";
		};
		try {
			return period(column, unit, text.length() == 10 ? LocalDate.parse(text).atStartOfDay() : LocalDateTime.parse(text.replace(' ', 'T')), schema);
		}
		catch (DateTimeParseException e) {
			return null;
		}
	}

	private static Period period(Column column, String unit, LocalDateTime start, Map<String, TableInfo> schema) {
		UnaryOperator<LocalDateTime> next = next(unit);
		return next == null || !isStart(unit, start) || !isTime(column, schema) ? null : new Period(column, text(start), text(next.apply(start)));
	}

	private static UnaryOperator<LocalDateTime> next(String unit) {
		return switch (unit) {
			case "minute" -> start -> start.plusMinutes(1);
			case "hour" -> start -> start.plusHours(1);
			case "day" -> start -> start.plusDays(1);
			case "week" -> start -> start.plusWeeks(1);
			case "month" -> start -> start.plusMonths(1);
			case "quarter" -> start -> start.plusMonths(3);
			case "year" -> start -> start.plusYears(1);
			default -> null;
		};
	}

	/** 구간의 시작이 아닌 값과 비교하면 뜻이 달라 바꾸지 않는다. */
	private static boolean isStart(String unit, LocalDateTime start) {
		boolean midnight = start.toLocalTime().equals(LocalTime.MIDNIGHT);
		return switch (unit) {
			case "minute" -> start.getSecond() == 0 && start.getNano() == 0;
			case "hour" -> start.getMinute() == 0 && start.getSecond() == 0 && start.getNano() == 0;
			case "week" -> midnight && start.getDayOfWeek() == DayOfWeek.MONDAY;
			case "month" -> midnight && start.getDayOfMonth() == 1;
			case "quarter" -> midnight && start.getDayOfMonth() == 1 && start.getMonthValue() % 3 == 1;
			case "year" -> midnight && start.getDayOfYear() == 1;
			default -> midnight;
		};
	}

	private static String text(LocalDateTime time) {
		return "'" + time.format(DateTimeFormatter.ofPattern(time.toLocalTime().equals(LocalTime.MIDNIGHT) ? "uuuu-MM-dd" : "uuuu-MM-dd HH:mm:ss")) + "'";
	}

	private static Expression plain(Expression expression) {
		return expression instanceof ParenthesedExpressionList<?> group && group.size() == 1 ? plain(group.get(0)) : expression;
	}

	private static boolean isTime(Column column, Map<String, TableInfo> schema) {
		return Set.of("date", "timestamp").contains(type(column, schema));
	}

	private static String type(Column column, Map<String, TableInfo> schema) {
		String name = QueryShapeAnalyzer.clean(column.getColumnName());
		return schema.values().stream().map(table -> table.columns().get(name)).filter(type -> type != null).findFirst().orElse("");
	}

}
