package com.querysentinel.advisor;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.time.temporal.IsoFields;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.CastExpression;
import net.sf.jsqlparser.expression.DateTimeLiteralExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExtractExpression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.SignedExpression;
import net.sf.jsqlparser.expression.operators.arithmetic.Addition;
import net.sf.jsqlparser.expression.operators.arithmetic.Division;
import net.sf.jsqlparser.expression.operators.arithmetic.Subtraction;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.schema.Column;

/** 날짜와 시각 컬럼을 연, 월, 일로 자르거나 옮겨 비교하는 조건. 잘라 낸 값이 가리키는 구간을 컬럼과 직접 비교한다. */
final class TimeConditions {

	static final List<Function<Condition, String>> RULES = List.of(TimeConditions::period, TimeConditions::samePeriodAsNow, TimeConditions::monthsAgo,
			TimeConditions::daysApart, TimeConditions::daysAround, TimeConditions::zoned, TimeConditions::epoch, TimeConditions::postgresEpoch, TimeConditions::utcEpoch,
			TimeConditions::dateShifted, TimeConditions::asText, TimeConditions::movedDate,
			TimeConditions::existing);

	private static final Pattern TEXT_TYPE = Pattern.compile("(?i)(char|varchar|character varying|text)\\s*(?:\\(\\s*(\\d+)\\s*\\))?");

	/**
	 * 날짜나 시각을 글자로 읽는 식({@code CONCAT(d, '')}, {@code CAST(t AS char(19))})의 안쪽 식. 시각이 잘리면 null.
	 * PostgreSQL의 글자 표기는 세션의 DateStyle을 따라 대상 앱의 설정을 알 수 없으므로 풀지 않는다.
	 */
	static Expression shown(Expression expression, Condition.Columns columns) {
		if (columns.isPostgres()) {
			return null;
		}
		Expression inner = NumberConditions.emptyJoined(expression);
		Integer length = null;
		if (inner == null && expression instanceof CastExpression cast && cast.getColDataType() != null) {
			Matcher type = TEXT_TYPE.matcher(cast.getColDataType().toString());
			if (!type.matches()) {
				return null;
			}
			length = type.group(2) != null ? Integer.valueOf(type.group(2)) : null;
			inner = cast.getLeftExpression();
		}
		if (inner == null) {
			inner = Condition.converted(expression, "CHAR");
		}
		if (inner == null) {
			return null;
		}
		inner = Condition.plain(inner);
		boolean date = day(inner) != null && columns.isTime(day(inner)) || "date".equals(columns.type(inner));
		return (date || columns.isTime(inner)) && (length == null || length >= (date ? 10 : 19)) ? inner : null;
	}

	private static final Pattern MOVED = Pattern.compile("(?i)(?:DATE_(ADD|SUB)\\((.+), INTERVAL '?(\\d{1,4})'? (DAY|WEEK|MONTH|YEAR)\\)|(.+?) ([+-]) INTERVAL '?(\\d{1,4})'? ?(DAY|WEEK|MONTH|YEAR)S?'?)");

	/**
	 * {@code DATE_ADD(DATE(t), INTERVAL 2 DAY) = '2026-03-17'}, {@code t + INTERVAL '1 month' >= '2026-04-15'}: 옮긴 만큼을 값에서 되돌린다.
	 * 달과 해를 더하면 말일이 당겨지므로, 경계가 27일 이하인 날의 0시이고 크기를 비교할 때만 되돌릴 수 있다.
	 */
	private static String movedDate(Condition condition) {
		Matcher moved = MOVED.matcher(condition.left().toString());
		String text = condition.text() != null ? condition.text() : dateLiteral(condition.right());
		LocalDateTime target = moment(text);
		if (target == null || !target.toLocalTime().equals(java.time.LocalTime.MIDNIGHT) || !moved.matches()) {
			return null;
		}
		boolean function = moved.group(1) != null;
		Expression base = Condition.plain(ConditionRewriter.parse(moved.group(function ? 2 : 5) + " IS NULL") instanceof IsNullExpression test ? test.getLeftExpression() : null);
		Expression cut = base == null ? null : day(base);
		Expression column = cut != null ? cut : base;
		if (!(column instanceof Column) || !condition.columns().isTime(column)) {
			return null;
		}
		long count = Long.parseLong(moved.group(function ? 3 : 7));
		boolean added = function ? "ADD".equalsIgnoreCase(moved.group(1)) : "+".equals(moved.group(6));
		ChronoUnit unit = ChronoUnit.valueOf(moved.group(function ? 4 : 8).toUpperCase(Locale.ROOT) + "S");
		LocalDateTime back = added ? target.minus(count, unit) : target.plus(count, unit);
		if (unit == ChronoUnit.MONTHS || unit == ChronoUnit.YEARS) {
			// 28일은 >=와 <만 정확하다. 1월 29~31일이 모두 2월 28일로 당겨지기 때문이다
			if (condition.isEquality() || target.getDayOfMonth() > (condition.operator().matches(">=|<") ? 28 : 27)) {
				return null;
			}
		}
		// 시각 컬럼에 날이나 주를 더한 것은 다른 규칙이 다룬다
		else if (cut == null) {
			return null;
		}
		return cut != null ? dayRange(condition, column, back, condition.operator()) : "%s %s %s".formatted(column, condition.operator(), literal(back));
	}

	/** {@code CONCAT(d, '') = '2026-03-15'}: 날짜를 쓴 글자의 순서는 날짜의 순서다. */
	private static String asText(Condition condition) {
		Expression value = shown(condition.left(), condition.columns());
		String text = condition.text();
		if (value == null || text == null || !text.matches("[1-9]\\d{3}-\\d{2}-\\d{2}")) {
			return null;
		}
		Period period = of(text.replace("-", ""));
		if (period == null) {
			return null;
		}
		if ("date".equals(condition.columns().type(value))) {
			return "%s %s '%s'".formatted(value, condition.operator(), text);
		}
		Expression cut = day(value);
		return cut == null ? null : range(condition, cut, period);
	}

	/** 정수 초를 UTC 시각으로 읽는 PostgreSQL의 식. 세션 시간대와 무관하다. */
	private static final Pattern UTC_EPOCH = Pattern.compile("(?i)to_timestamp\\([\\w.\"]+\\) AT TIME ZONE 'UTC'");

	/** 구간 하나. 끝은 들어가지 않는다. */
	record Period(LocalDateTime start, ChronoUnit unit, int count) {

		LocalDateTime end() {
			return start.plus(count, unit);
		}

	}

	/** 컬럼과, 자르기 전에 더한 분 */
	private record Source(Expression column, long minutes, boolean zone) {
	}

	private static final Pattern SHIFT = Pattern.compile("(?i)DATE_(ADD|SUB)\\(([\\w.`]+), INTERVAL (\\d{1,6}) (MINUTE|HOUR|DAY|WEEK)\\)|([\\w.`]+) ([+-]) INTERVAL '?(\\d{1,6}) (MINUTE|HOUR|DAY|WEEK)S?'?");

	private static final Pattern OFFSET = Pattern.compile("([+-])(\\d{2}):(\\d{2})");

	/** 한 번 계산하면 되는 지금 시각 */
	private static final String NOW = "(?:(?:NOW|CURRENT_TIMESTAMP|LOCALTIMESTAMP|CURDATE)\\(\\)|CURRENT_DATE(?:\\(\\))?|CURRENT_TIMESTAMP|DATE\\(NOW\\(\\)\\))";

	private static final Pattern MOMENT = Pattern.compile("(?i)" + NOW + "(?: [+-] INTERVAL \\d+ (?:MINUTE|HOUR|DAY|WEEK|MONTH|YEAR))?|DATE_(?:ADD|SUB)\\(" + NOW + ", INTERVAL \\d+ (?:MINUTE|HOUR|DAY|WEEK|MONTH|YEAR)\\)");

	private static final Map<String, String> MYSQL_FORMAT = Map.of("%Y", "uuuu", "%m", "MM", "%d", "dd", "%H", "HH", "%i", "mm", "%s", "ss", "%S", "ss");

	private static final Map<String, String> POSTGRES_FORMAT = Map.of("YYYY", "uuuu", "MM", "MM", "DD", "dd", "HH24", "HH", "MI", "mm", "SS", "ss");

	private static final List<String> FIELDS = List.of("uuuu", "MM", "dd", "HH", "mm", "ss");

	private static final List<ChronoUnit> UNITS = List.of(ChronoUnit.YEARS, ChronoUnit.MONTHS, ChronoUnit.DAYS, ChronoUnit.HOURS, ChronoUnit.MINUTES, ChronoUnit.SECONDS);

	private TimeConditions() {
	}

	private static String period(Condition condition) {
		Expression left = condition.left();
		Expression cut = null;
		String digits = null;
		String text = condition.text() != null ? condition.text() : condition.number() == null ? dateLiteral(condition.right()) : condition.number().toString();
		if (text == null) {
			return null;
		}
		Period period = null;
		if (first(condition, "YEAR") instanceof Expression year) {
			cut = year;
			digits = text.matches("[1-9]\\d{3}") ? text : null;
		}
		else if (left instanceof ExtractExpression extract && extract.getName() != null && extract.getName().toUpperCase(Locale.ROOT).matches("YEAR|YEAR_MONTH")) {
			cut = Condition.plain(extract.getExpression());
			digits = text.matches("[1-9]\\d{3}" + ("YEAR".equalsIgnoreCase(extract.getName()) ? "" : "\\d{2}")) ? text : null;
		}
		else if (day(left) instanceof Expression day) {
			cut = day;
			digits = text.matches("\\d{4}-\\d{2}-\\d{2}") ? text.replace("-", "") : null;
		}
		else if (first(condition, "LAST_DAY") instanceof Expression end) {
			cut = end;
			period = lastDay(text);
		}
		else if (!condition.arguments("DATE_FORMAT", 2).isEmpty()) {
			cut = condition.arguments("DATE_FORMAT", 2).get(0);
			String format = Condition.text(condition.arguments("DATE_FORMAT", 2).get(1));
			period = condition.isEquality() && dateLast(format, text) instanceof String day ? of(day) : formatted(format, text, MYSQL_FORMAT, "%\\w");
		}
		else if (!condition.arguments("TO_CHAR", 2).isEmpty()) {
			cut = condition.arguments("TO_CHAR", 2).get(0);
			String format = Condition.text(condition.arguments("TO_CHAR", 2).get(1));
			period = condition.isEquality() && dateLast(format, text) instanceof String day ? of(day)
					: "IYYYIW".equals(format) || "IYYY-IW".equals(format) ? week(text) : formatted(format, text, POSTGRES_FORMAT, "YYYY|HH24|MM|DD|MI|SS|[A-Z]+");
		}
		else if (joined(left) instanceof Column column) {
			cut = column;
			digits = text.replace("-", "").matches("[1-9]\\d{5}(\\d{2})?") ? text.replace("-", "") : null;
			digits = digits != null && digits.length() == joinedDigits(left) ? digits : null;
		}
		else if (condition.isEquality() && letters(condition) instanceof Expression column) {
			cut = column;
			period = written(text);
		}
		period = period == null && digits != null ? of(digits) : period;
		return cut == null || period == null ? null : range(condition, cut, period);
	}

	/** {@code date '2026-03-15'}, {@code timestamp '2026-03-15 09:00:00'}의 글자. 시간대가 있는 값은 읽지 않는다. */
	static String dateLiteral(Expression expression) {
		return expression instanceof DateTimeLiteralExpression literal && literal.getType() != null && literal.getType().name().matches("DATE|TIMESTAMP")
				? literal.getValue().replace("'", "") : null;
	}

	/** ISO 주. {@code 202533}은 그 주 월요일부터 7일이다. */
	private static Period week(String text) {
		Matcher parts = Pattern.compile("([1-9]\\d{3})-?(\\d{2})").matcher(text);
		if (!parts.matches()) {
			return null;
		}
		int week = Integer.parseInt(parts.group(2));
		LocalDate first = LocalDate.of(Integer.parseInt(parts.group(1)), 1, 4);
		LocalDate monday = first.with(DayOfWeek.MONDAY).plusWeeks(week - 1L);
		return week < 1 || monday.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) != week ? null : new Period(monday.atStartOfDay(), ChronoUnit.DAYS, 7);
	}

	/** {@code DATE(x)}, {@code CAST(x AS DATE)}, {@code x::date}, {@code CONVERT(x, DATE)} */
	static Expression day(Expression expression) {
		if (expression instanceof CastExpression cast && cast.getColDataType() != null && "date".equalsIgnoreCase(cast.getColDataType().getDataType())) {
			return Condition.plain(cast.getLeftExpression());
		}
		if (Condition.converted(expression, "DATE") instanceof Expression converted) {
			return converted;
		}
		return Condition.arguments(expression, "DATE", 1).stream().findFirst().orElse(null);
	}

	private static Expression first(Condition condition, String function) {
		return condition.arguments(function, 1).stream().findFirst().orElse(null);
	}

	/** {@code LEFT(시각, 7) = '2026-03'}처럼 시각을 글자로 읽어 앞부분을 비교하는 식의 컬럼. PostgreSQL은 글자로 바꿔 적어야 한다. */
	private static Expression letters(Condition condition) {
		List<Expression> left = condition.arguments("LEFT", 2);
		if (left.isEmpty()) {
			left = Stream.of("SUBSTRING", "SUBSTR", "MID").map(name -> condition.arguments(name, 3)).filter(each -> !each.isEmpty())
				.filter(each -> Long.valueOf(1).equals(Condition.number(each.get(1)))).map(each -> List.of(each.get(0), each.get(2))).findFirst().orElse(List.of());
		}
		if (left.isEmpty() || condition.text() == null) {
			return null;
		}
		Expression shown = shown(left.getFirst(), condition.columns());
		Expression column = shown != null ? shown : left.getFirst();
		return condition.columns().isTime(column) && Long.valueOf(condition.text().length()).equals(Condition.number(left.get(1)))
				&& (condition.text().length() <= 10 || !"date".equals(condition.columns().type(column))) ? column : null;
	}

	/** {@code 2026}, {@code 2026-03}, {@code 2026-03-15}, {@code 2026-03-15 09}, {@code 2026-03-15 09:30} */
	static Period written(String text) {
		return text.matches("[1-9]\\d{3}(-\\d{2}(-\\d{2}( \\d{2}(:\\d{2})?)?)?)?") ? of(text.replaceAll("\\D", "")) : null;
	}

	/** {@code 2026-03-0}은 1~9일, {@code 2026-03-1}은 10~19일이다. 그 달에 없는 날뿐이면 null */
	static Period tensOfDays(String text) {
		if (!text.matches("[1-9]\\d{3}-\\d{2}-[0-3]")) {
			return null;
		}
		Period month = written(text.substring(0, 7));
		if (month == null) {
			return null;
		}
		int tens = (text.charAt(text.length() - 1) - '0') * 10;
		int first = Math.max(tens, 1);
		int end = Math.min(tens + 10, month.start().toLocalDate().lengthOfMonth() + 1);
		return first >= end ? null : new Period(month.start().withDayOfMonth(first), ChronoUnit.DAYS, end - first);
	}

	/** @param digits {@code yyyy}부터 {@code yyyyMMddHHmmss}까지 */
	static Period of(String digits) {
		int unit = digits.length() / 2 - 2;
		String full = digits + "00000101000000".substring(digits.length());
		try {
			return new Period(LocalDateTime.of(Integer.parseInt(full.substring(0, 4)), Integer.parseInt(full.substring(4, 6)), Integer.parseInt(full.substring(6, 8)),
					Integer.parseInt(full.substring(8, 10)), Integer.parseInt(full.substring(10, 12)), Integer.parseInt(full.substring(12))), UNITS.get(unit), 1);
		}
		catch (DateTimeException e) {
			return null;
		}
	}

	private static Period lastDay(String text) {
		if (!text.matches("\\d{4}-\\d{2}-\\d{2}") || of(text.replace("-", "")) == null) {
			return null;
		}
		LocalDate day = LocalDate.parse(text);
		return day.getDayOfMonth() == day.lengthOfMonth() ? new Period(day.withDayOfMonth(1).atStartOfDay(), ChronoUnit.MONTHS, 1) : null;
	}

	/** 큰 단위부터 빠짐없이 적은 형식이면 글자 순서와 시간 순서가 같다. */
	/** {@code 07/15/2026}처럼 연도가 뒤에 오는 날짜 형식. 순서 비교는 못 하지만 등식은 그 하루다. {@code yyyyMMdd}로 돌려준다. */
	private static String dateLast(String format, String text) {
		Matcher shape = format == null || text == null ? null : Pattern.compile("(%m|MM|%d|DD)([-/.])(%m|MM|%d|DD)\\2(%Y|YYYY)").matcher(format);
		if (shape == null || !shape.matches()) {
			return null;
		}
		boolean monthFirst = shape.group(1).matches("%m|MM");
		if (monthFirst == shape.group(3).matches("%m|MM")) {
			return null;
		}
		String separator = Pattern.quote(shape.group(2));
		Matcher date = Pattern.compile("(\\d{2})" + separator + "(\\d{2})" + separator + "([1-9]\\d{3})").matcher(text);
		return date.matches() ? date.group(3) + date.group(monthFirst ? 1 : 2) + date.group(monthFirst ? 2 : 1) : null;
	}

	private static Period formatted(String format, String text, Map<String, String> tokens, String token) {
		if (format == null || text == null) {
			return null;
		}
		StringBuilder regex = new StringBuilder();
		int fields = 0;
		int end = 0;
		Matcher each = Pattern.compile(token).matcher(format);
		while (each.find()) {
			if (fields >= FIELDS.size() || !FIELDS.get(fields).equals(tokens.get(each.group()))) {
				return null;
			}
			regex.append(Pattern.quote(format.substring(end, each.start()))).append(fields++ == 0 ? "([1-9]\\d{3})" : "(\\d{2})");
			end = each.end();
		}
		Matcher parts = Pattern.compile(regex + Pattern.quote(format.substring(end))).matcher(text);
		if (fields == 0 || format.contains("%%") || !parts.matches()) {
			return null;
		}
		StringBuilder digits = new StringBuilder();
		for (int i = 1; i <= fields; i++) {
			digits.append(parts.group(i));
		}
		return of(digits.toString());
	}

	/** {@code YEAR(c) * 100 + MONTH(c)}, {@code CONCAT(YEAR(c), '-', LPAD(MONTH(c), 2, '0'))}의 컬럼 */
	private static Column joined(Expression expression) {
		return joinedDigits(expression) == 0 ? null : Condition.onlyColumn(expression);
	}

	private static int joinedDigits(Expression expression) {
		Column column = Condition.onlyColumn(expression);
		if (column == null || expression instanceof Column) {
			return 0;
		}
		String shape = expression.toString().replace(column.toString(), "c").replaceAll("[\\s()]", "").toUpperCase(Locale.ROOT)
			.replaceAll("EXTRACT(YEAR|MONTH|DAY)FROMC", "$1C").replace("DAYOFMONTH", "DAY");
		return switch (shape) {
			case "YEARC*100+MONTHC", "CONCATYEARC,'-',LPADMONTHC,2,'0'", "CONCATYEARC,LPADMONTHC,2,'0'", "CONCATYEARC,'-',LPADMONTHC,2,0" -> 6;
			case "YEARC*10000+MONTHC*100+DAYC" -> 8;
			default -> 0;
		};
	}

	/** 자르기 전의 컬럼. 고정된 시간을 더했거나 시간대를 바꿨으면 그만큼을 구간에서 되돌린다. */
	private static Source source(Condition condition, Expression cut) {
		if (condition.columns().isTime(cut)) {
			return new Source(cut, 0, false);
		}
		Column column = Condition.onlyColumn(cut);
		if (column == null || !condition.columns().isTime(column) || "date".equals(condition.columns().type(column))) {
			return null;
		}
		Matcher shift = SHIFT.matcher(cut.toString());
		if (shift.matches()) {
			boolean function = shift.group(1) != null;
			long minutes = Long.parseLong(shift.group(function ? 3 : 7)) * switch (shift.group(function ? 4 : 8).toUpperCase(Locale.ROOT)) {
				case "MINUTE" -> 1;
				case "HOUR" -> 60;
				case "DAY" -> 24 * 60;
				default -> 7 * 24 * 60;
			};
			boolean added = function ? "ADD".equalsIgnoreCase(shift.group(1)) : "+".equals(shift.group(6));
			return new Source(column, added ? minutes : -minutes, false);
		}
		List<Expression> zones = Condition.arguments(cut, "CONVERT_TZ", 3);
		Integer from = zones.isEmpty() || zones.get(0) != column ? null : offset(Condition.text(zones.get(1)));
		Integer to = zones.isEmpty() ? null : offset(Condition.text(zones.get(2)));
		return from == null || to == null ? null : new Source(column, to - from, true);
	}

	private static Integer offset(String text) {
		Matcher offset = OFFSET.matcher(text == null ? "" : text);
		return offset.matches() ? (offset.group(1).equals("-") ? -1 : 1) * (Integer.parseInt(offset.group(2)) * 60 + Integer.parseInt(offset.group(3))) : null;
	}

	static String range(Condition condition, Expression cut, Period period) {
		Source source = source(condition, cut);
		if (source == null) {
			return unixRange(condition, cut, period);
		}
		// CONVERT_TZ는 이 범위 밖의 시각을 바꾸지 않고 그대로 돌려준다
		if (source.zone() && (period.start().getYear() < 1971 || period.start().getYear() > 2036)) {
			return null;
		}
		String found = range(source.column().toString(), condition.operator(), literal(period.start().minusMinutes(source.minutes())), literal(period.end().minusMinutes(source.minutes())));
		if (period.end().getYear() <= 9999 || !found.contains("'+")) {
			return found;
		}
		// 9999년의 끝은 다섯 자리 해다. PostgreSQL은 그대로 읽고, MySQL의 날짜는 9999년까지라 위 경계가 필요 없다
		if (condition.columns().isPostgres()) {
			return found.replace("'+", "'");
		}
		return condition.isEquality() ? source.column() + " >= " + literal(period.start().minusMinutes(source.minutes())) : null;
	}

	static String range(String column, String operator, String start, String end) {
		return switch (operator) {
			case "=" -> "%s >= %s AND %s < %s".formatted(column, start, column, end);
			case ">" -> column + " >= " + end;
			case ">=" -> column + " >= " + start;
			case "<" -> column + " < " + start;
			default -> column + " < " + end;
		};
	}

	static String literal(LocalDateTime time) {
		return "'" + time.format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")) + "'";
	}

	/** {@code DATE(FROM_UNIXTIME(c)) = '2026-03-15'}. c / 1000처럼 밀리초로 적은 컬럼도 된다. */
	private static String unixRange(Condition condition, Expression cut, Period period) {
		if (utcColumn(condition, cut) instanceof Column epoch) {
			return range(epoch.toString(), condition.operator(), String.valueOf(period.start().toEpochSecond(ZoneOffset.UTC)),
					String.valueOf(period.end().toEpochSecond(ZoneOffset.UTC)));
		}
		Expression seconds = Condition.arguments(cut, "FROM_UNIXTIME", 1).stream().findFirst().orElse(null);
		boolean millis = seconds instanceof Division division && Long.valueOf(1000).equals(Condition.number(Condition.plain(division.getRightExpression())));
		Expression column = millis ? Condition.plain(((Division) seconds).getLeftExpression()) : seconds;
		if (column == null || !condition.columns().isInteger(column) || period.start().getYear() < 1971 || period.start().getYear() > 2036) {
			return null;
		}
		String times = millis ? " * 1000" : "";
		String bounds = range(column.toString(), condition.operator(), "UNIX_TIMESTAMP(" + literal(period.start()) + ")" + times, "UNIX_TIMESTAMP(" + literal(period.end()) + ")" + times);
		// FROM_UNIXTIME은 0보다 작거나 너무 큰 수를 NULL로 바꾼다
		return switch (condition.operator()) {
			case "<", "<=" -> column + " >= 0 AND " + bounds;
			case ">", ">=" -> bounds + " AND " + column + " < " + (millis ? "32536771200000" : "32536771200");
			default -> bounds;
		};
	}

	/** {@code FROM_UNIXTIME(c) >= '2026-03-15'} */
	private static String epoch(Condition condition) {
		LocalDateTime moment = condition.isEquality() ? null : moment(condition.text());
		if (moment == null || condition.arguments("FROM_UNIXTIME", 1).isEmpty()) {
			return null;
		}
		String bounds = unixRange(condition.with(condition.left(), condition.operator().substring(0, 1).equals("<") ? "<" : ">=", condition.right()), condition.left(),
				new Period(moment, ChronoUnit.SECONDS, 1));
		// 정수 초이므로 한 시각과의 비교는 경계만 옮기면 된다. 밀리초 컬럼은 초보다 잘아 >=와 <만 바꾼다
		if (bounds == null || condition.operator().equals(">=") || condition.operator().equals("<")) {
			return bounds;
		}
		return bounds.contains("* 1000") ? null : bounds.replaceFirst(condition.operator().equals(">") ? " >= UNIX" : " < UNIX", " " + condition.operator() + " UNIX");
	}

	/** {@code to_timestamp(c) >= '2026-03-15'} */
	private static String postgresEpoch(Condition condition) {
		List<Expression> arguments = condition.arguments("TO_TIMESTAMP", 1);
		LocalDateTime moment = moment(condition.text());
		return arguments.isEmpty() || moment == null || !condition.columns().isInteger(arguments.getFirst()) ? null
				: "%s %s CAST(EXTRACT(EPOCH FROM CAST(%s AS timestamptz)) AS bigint)".formatted(arguments.getFirst(), condition.operator(), literal(moment));
	}

	private static Column utcColumn(Condition condition, Expression expression) {
		Column column = expression != null && UTC_EPOCH.matcher(expression.toString()).matches() ? Condition.onlyColumn(expression) : null;
		return column != null && condition.columns().isPostgres() && condition.columns().isInteger(column) ? column : null;
	}

	/** {@code to_timestamp(c) AT TIME ZONE 'UTC' >= timestamp '2026-03-15'} → {@code c >= 1773532800} */
	private static String utcEpoch(Condition condition) {
		Column column = utcColumn(condition, condition.left());
		LocalDateTime moment = moment(condition.text() != null ? condition.text() : dateLiteral(condition.right()));
		return column == null || moment == null || condition.isEquality() ? null
				: "%s %s %d".formatted(column, condition.operator(), moment.toEpochSecond(ZoneOffset.UTC));
	}

	/** PostgreSQL의 날짜 계산. {@code d + 5 = date 'X'}, {@code d - date 'X' = 0}, {@code date 'X' - CAST(t AS date) <= 3} */
	private static String dateShifted(Condition condition) {
		if (!condition.columns().isPostgres() || !(condition.left() instanceof Addition || condition.left() instanceof Subtraction)) {
			return null;
		}
		BinaryExpression both = (BinaryExpression) condition.left();
		boolean added = both instanceof Addition;
		Expression first = Condition.plain(both.getLeftExpression());
		Expression second = Condition.plain(both.getRightExpression());
		Long days = Condition.number(second);
		// 날짜 ± 일 수를 날짜와 비교
		Expression dated = day(first) != null && condition.columns().isTime(day(first)) ? day(first) : "date".equals(condition.columns().type(first)) ? first : null;
		if (days != null && dated != null) {
			LocalDateTime target = moment(dateLiteral(condition.right()));
			return target == null ? null : dayRange(condition, dated, target.plusDays(added ? -days : days), condition.operator());
		}
		if (added || condition.number() == null) {
			return null;
		}
		// 날짜 - 날짜를 일 수와 비교
		boolean columnFirst = dateLiteral(second) != null;
		LocalDateTime base = moment(dateLiteral(columnFirst ? second : first));
		Expression side = columnFirst ? first : second;
		Expression column = day(side) instanceof Expression cut ? cut : side;
		if (base == null || !condition.columns().isTime(column) || column == side && !"date".equals(condition.columns().type(column))) {
			return null;
		}
		return dayRange(condition, column, base.plusDays(columnFirst ? condition.number() : -condition.number()),
				columnFirst ? condition.operator() : Condition.FLIPPED.get(condition.operator()));
	}

	private static String dayRange(Condition condition, Expression column, LocalDateTime day, String operator) {
		Period period = new Period(day, ChronoUnit.DAYS, 1);
		return "date".equals(condition.columns().type(column)) && operator.equals("=") ? column + " = '" + day.toLocalDate() + "'"
				: range(column.toString(), operator, literal(period.start()), literal(period.end()));
	}

	static LocalDateTime moment(String text) {
		try {
			return text == null ? null : text.matches("\\d{4}-\\d{2}-\\d{2}") ? LocalDate.parse(text).atStartOfDay()
					: text.matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}") ? LocalDateTime.parse(text.replace(' ', 'T')) : null;
		}
		catch (DateTimeException e) {
			return null;
		}
	}

	/** {@code CONVERT_TZ(c, '+00:00', '+09:00') >= '2026-03-15'} */
	private static String zoned(Condition condition) {
		LocalDateTime moment = moment(condition.text());
		Source source = moment == null || condition.arguments("CONVERT_TZ", 3).isEmpty() ? null : source(condition, condition.left());
		return source == null || moment.getYear() < 1971 || moment.getYear() > 2036 ? null
				: "%s %s %s".formatted(source.column(), condition.operator(), literal(moment.minusMinutes(source.minutes())));
	}

	/** {@code YEAR(c) = YEAR(NOW())}처럼 지금을 똑같이 자른 값과 비교하는 식 */
	private static String samePeriodAsNow(Condition condition) {
		if (!(Condition.onlyColumn(condition.left()) instanceof Column column) || !condition.columns().isTime(column)
				|| condition.columns().isPostgres() && !condition.right().toString().matches("(?i)CURDATE\\(\\)|CURRENT_DATE(\\(\\))?")) {
			return null;
		}
		if (day(condition.left()) == column) {
			String day = today(condition.right());
			return day == null ? null : range(column.toString(), condition.operator(), day, day + " + INTERVAL 1 DAY");
		}
		String shape = condition.left().toString().replace(column.toString(), "@");
		String[] around = shape.split("@", -1);
		String right = condition.right().toString();
		long years = 0;
		Matcher moved = Pattern.compile("(YEAR\\(.+\\)) ([+-]) (\\d{1,3})").matcher(right);
		if (shape.equalsIgnoreCase("YEAR(@)") && moved.matches()) {
			right = moved.group(1);
			years = Long.parseLong(moved.group(2) + moved.group(3));
		}
		if (around.length != 2 || right.length() <= around[0].length() + around[1].length() || !right.toUpperCase(Locale.ROOT).startsWith(around[0].toUpperCase(Locale.ROOT))
				|| !right.endsWith(around[1])) {
			return null;
		}
		String moment = right.substring(around[0].length(), right.length() - around[1].length());
		if (!MOMENT.matcher(moment).matches()) {
			return null;
		}
		String unit = switch (shape.toUpperCase(Locale.ROOT)) {
			case "YEAR(@)", "EXTRACT(YEAR FROM @)" -> "YEAR";
			case "EXTRACT(YEAR_MONTH FROM @)", "LAST_DAY(@)" -> "MONTH";
			case "YEARWEEK(@)", "YEARWEEK(@, 0)" -> "SUNDAY";
			case "YEARWEEK(@, 1)", "YEARWEEK(@, 3)" -> "MONDAY";
			default -> null;
		};
		Matcher format = Pattern.compile("DATE_FORMAT\\(@, '%Y(\\W?%m(\\W?%d)?)?'\\)").matcher(shape);
		if (format.matches()) {
			unit = format.group(1) == null ? "YEAR" : format.group(2) == null ? "MONTH" : "DAY";
		}
		return unit == null ? null : around(column, condition.operator(), moment, unit, years);
	}

	private static String around(Column column, String operator, String moment, String unit, long years) {
		String start = switch (unit) {
			case "YEAR" -> "MAKEDATE(YEAR(" + moment + ")" + (years == 0 ? "" : years > 0 ? " + " + years : " - " + -years) + ", 1)";
			case "MONTH" -> "CAST(DATE_FORMAT(" + moment + ", '%Y-%m-01') AS DATE)";
			case "SUNDAY" -> "DATE(" + moment + ") - INTERVAL DAYOFWEEK(" + moment + ") - 1 DAY";
			case "MONDAY" -> "DATE(" + moment + ") - INTERVAL WEEKDAY(" + moment + ") DAY";
			default -> "DATE(" + moment + ")";
		};
		String length = unit.endsWith("DAY") && !unit.equals("DAY") ? "7 DAY" : "1 " + unit;
		return range(column.toString(), operator, start, start + " + INTERVAL " + length);
	}

	/** 시각이 없는 날짜 하나로 계산되는 식 */
	private static String today(Expression expression) {
		String text = expression.toString();
		if (text.matches("(?i)(?:CURDATE\\(\\)|CURRENT_DATE(\\(\\))?|DATE\\(NOW\\(\\)\\))( [+-] INTERVAL \\d+ (DAY|WEEK|MONTH|YEAR))?|DATE_(ADD|SUB)\\((?:CURDATE\\(\\)|CURRENT_DATE(\\(\\))?), INTERVAL \\d+ (DAY|WEEK|MONTH|YEAR)\\)")) {
			return text;
		}
		return day(expression) instanceof Expression moment && MOMENT.matcher(moment.toString()).matches() ? text : null;
	}

	/** {@code PERIOD_DIFF(DATE_FORMAT(NOW(), '%Y%m'), DATE_FORMAT(c, '%Y%m')) = 1}: 지난달 */
	private static String monthsAgo(Condition condition) {
		List<Expression> months = condition.arguments("PERIOD_DIFF", 2);
		if (months.isEmpty() || condition.number() == null) {
			return null;
		}
		Expression now = month(months.get(0));
		Expression column = month(months.get(1));
		if (now == null || !condition.columns().isTime(column) || !MOMENT.matcher(now.toString()).matches()) {
			return null;
		}
		String start = "CAST(DATE_FORMAT(" + now + ", '%Y-%m-01') AS DATE)";
		return range(column.toString(), Condition.FLIPPED.get(condition.operator()), moved(start, -condition.number(), "MONTH"), moved(start, 1 - condition.number(), "MONTH"));
	}

	private static Expression month(Expression expression) {
		if (expression instanceof ExtractExpression extract && "YEAR_MONTH".equalsIgnoreCase(extract.getName())) {
			return extract.getExpression();
		}
		List<Expression> arguments = Condition.arguments(expression, "DATE_FORMAT", 2);
		return !arguments.isEmpty() && "%Y%m".equals(Condition.text(arguments.get(1))) ? arguments.getFirst() : null;
	}

	/** {@code DATEDIFF(NOW(), c) <= 7} → {@code c >= DATE(NOW()) - INTERVAL 7 DAY} */
	private static String daysApart(Condition condition) {
		List<Expression> days = condition.arguments("DATEDIFF", 2);
		if (days.isEmpty() || condition.number() == null || condition.columns().isPostgres()) {
			return null;
		}
		boolean past = condition.columns().isTime(days.get(1));
		Expression column = days.get(past ? 1 : 0);
		Expression other = days.get(past ? 0 : 1);
		if (!condition.columns().isTime(column) || !(MOMENT.matcher(other.toString()).matches() || moment(Condition.text(other)) != null)) {
			return null;
		}
		long after = past ? -condition.number() : condition.number();
		return range(column.toString(), past ? Condition.FLIPPED.get(condition.operator()) : condition.operator(), moved("DATE(" + other + ")", after, "DAY"), moved("DATE(" + other + ")", after + 1, "DAY"));
	}

	/** {@code ABS(DATEDIFF(c, '2026-03-01')) <= 3}은 앞뒤 3일 사이다. */
	private static String daysAround(Condition condition) {
		List<Expression> absolute = condition.arguments("ABS", 1);
		if (absolute.isEmpty() || !condition.operator().startsWith("<") || condition.number() == null || condition.number() < 1
				|| Condition.arguments(absolute.getFirst(), "DATEDIFF", 2).isEmpty()) {
			return null;
		}
		String from = daysApart(condition.with(absolute.getFirst(), condition.operator().replace('<', '>'), new SignedExpression('-', new LongValue(condition.number()))));
		String to = daysApart(condition.with(absolute.getFirst(), condition.operator(), condition.right()));
		return from == null || to == null ? null : from + " AND " + to;
	}

	static String moved(String moment, long count, String unit) {
		return count == 0 ? moment : "%s %s INTERVAL %d %s".formatted(moment, count > 0 ? "+" : "-", Math.abs(count), unit);
	}

	/** LLM의 힌트로 만들어 둔 치환. PostgreSQL은 PostgresEquivalents가 맡는다. */
	private static String existing(Condition condition) {
		Column column = Condition.onlyColumn(condition.left());
		if (column == null || !condition.columns().isTime(column) || !Condition.isFixed(condition.right())) {
			return null;
		}
		// ADDDATE와 SUBDATE는 DATE_ADD, DATE_SUB와 같다. 숫자만 주면 일 수다
		String left = condition.left().toString().replaceFirst("(?i)^(ADD|SUB)DATE\\(([\\w.`]+), (\\d{1,6})\\)$", "DATE_$1($2, INTERVAL $3 DAY)")
			.replaceFirst("(?i)^(ADD|SUB)DATE\\(([\\w.`]+), INTERVAL ", "DATE_$1($2, INTERVAL ");
		String text = left + " " + condition.operator() + " " + condition.right();
		Expression whole = ConditionRewriter.parse(text);
		if (condition.columns().isPostgres()) {
			return PostgresEquivalents.same(whole, new HashMap<>(Map.of("only", condition.columns().table(column))));
		}
		return MysqlEquivalents.same(whole);
	}

}
