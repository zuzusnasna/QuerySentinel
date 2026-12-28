package com.querysentinel.advisor;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.CastExpression;
import net.sf.jsqlparser.expression.DateTimeLiteralExpression;
import net.sf.jsqlparser.expression.DoubleValue;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.SignedExpression;
import net.sf.jsqlparser.expression.TranscodingFunction;
import net.sf.jsqlparser.expression.operators.arithmetic.Addition;
import net.sf.jsqlparser.expression.operators.arithmetic.Concat;
import net.sf.jsqlparser.expression.operators.arithmetic.Division;
import net.sf.jsqlparser.expression.operators.arithmetic.IntegerDivision;
import net.sf.jsqlparser.expression.operators.arithmetic.Multiplication;
import net.sf.jsqlparser.expression.operators.arithmetic.Subtraction;
import net.sf.jsqlparser.schema.Column;

/** 숫자 컬럼을 계산하거나 글자로 바꿔 비교하는 조건. 계산을 상수 쪽으로 옮긴다. */
final class NumberConditions {

	/** MySQL의 나눗셈은 소수 넷째 자리에서 반올림한다. 이보다 작은 수로 나누면 그 때문에 경계가 바뀌지 않는다. */
	private static final long MAX_DIVISOR = 1000;

	/** 정수를 나눠 정수와 비교하면 차이가 1/나누는 수 이상이라, 만까지는 반올림해도 경계가 그대로다. */
	private static final long MAX_INTEGER_DIVISOR = 10_000;

	/** 정수를 나눈 값은 소수 아홉째 자리까지 계산해, 백만까지는 몫의 경계가 그대로다. MySQL 8.4에서 86400으로 확인했다. */
	private static final long MAX_BUCKET = 1_000_000;

	static final List<Function<Condition, String>> RULES = List.of(NumberConditions::added, NumberConditions::subtracted, NumberConditions::multiplied,
			NumberConditions::divided, NumberConditions::dividedToDecimal, NumberConditions::scaledDown, NumberConditions::integerDivided, NumberConditions::floored, NumberConditions::ceiled, NumberConditions::truncated,
			NumberConditions::rounded, NumberConditions::absolute, NumberConditions::negated, NumberConditions::signed, NumberConditions::greatest, NumberConditions::least,
			NumberConditions::writtenAsText, NumberConditions::padded, NumberConditions::formatted, NumberConditions::castToNumber, NumberConditions::address,
			NumberConditions::offsetKey,
			NumberConditions::textOfBoth, NumberConditions::flooredByRemainder, NumberConditions::leadingDigits);

	/**
	 * {@code LEFT(CONCAT(n, ''), 4) = '2024'}: 정수를 쓴 글자가 2024로 시작하는 값은 자릿수마다 한 범위다. 데이터의 자릿수를 가정하지 않는다.
	 */
	private static String leadingDigits(Condition condition) {
		List<Expression> cut = condition.arguments("LEFT", 2);
		if (cut.isEmpty()) {
			cut = List.of("SUBSTRING", "SUBSTR", "MID").stream().map(name -> condition.arguments(name, 3))
					.filter(each -> !each.isEmpty() && Long.valueOf(1).equals(Condition.number(each.get(1)))).map(each -> List.of(each.get(0), each.get(2))).findFirst().orElse(List.of());
		}
		String text = condition.text();
		if (cut.isEmpty() || !condition.isEquality() || text == null || !text.matches("[1-9]\\d{0,9}") || !Long.valueOf(text.length()).equals(Condition.number(cut.get(1)))) {
			return null;
		}
		Expression column = emptyJoined(cut.getFirst());
		if (column == null && cut.getFirst() instanceof CastExpression cast && cast.getColDataType() != null && cast.getColDataType().toString().matches("(?i)char|text")
				&& !(condition.columns().isPostgres() && cast.getColDataType().toString().equalsIgnoreCase("char"))) {
			column = cast.getLeftExpression();
		}
		// int까지는 열 자리다. bigint는 범위가 너무 많아진다
		if (!(column instanceof Column) || !condition.columns().isInteger(column) || "bigint".equals(condition.columns().type(column))) {
			return null;
		}
		long start = Long.parseLong(text);
		List<String> ranges = new ArrayList<>();
		for (long scale = 1, digits = text.length(); digits <= 10; digits++, scale *= 10) {
			ranges.add("%s >= %d AND %s < %d".formatted(column, start * scale, column, (start + 1) * scale));
		}
		return "(" + String.join(" OR ", ranges) + ")";
	}

	private NumberConditions() {
	}

	/** {@code o.id + 5 = s.ref} → {@code o.id = s.ref - 5}. 왼쪽에 연산이 있을 때만 옮겨, 옮긴 것을 되돌리지 않는다. */
	private static String offsetKey(Condition condition) {
		Expression left = condition.left();
		if (!condition.operator().equals("=") || !(left instanceof Addition || left instanceof Subtraction) || !(condition.right() instanceof Column other)) {
			return null;
		}
		BinaryExpression moved = (BinaryExpression) left;
		Expression column = Condition.plain(moved.getLeftExpression());
		Long amount = Condition.number(Condition.plain(moved.getRightExpression()));
		return amount == null || amount < 0 || !(column instanceof Column) || !condition.columns().isInteger(column) || !condition.columns().isInteger(other) ? null
				: amount == 0 ? column + " = " + other : "%s = %s %s %d".formatted(column, other, left instanceof Addition ? "-" : "+", amount);
	}

	/** {@code CONCAT(a.id, '') = CONCAT(b.id, '')} → {@code a.id = b.id}. 정수를 글자로 쓰는 방법은 하나라 글자가 같으면 값도 같다. PostgreSQL은 NULL을 빈 글자로 이어 다르다. */
	private static String textOfBoth(Condition condition) {
		Expression left = emptyJoined(condition.left());
		Expression right = emptyJoined(condition.right());
		return !condition.columns().isPostgres() && condition.isEquality() && left instanceof Column && right instanceof Column && condition.columns().isInteger(left) && condition.columns().isInteger(right)
				? left + " = " + right : null;
	}

	/** {@code CONCAT(x, '')}의 x. 아니면 null */
	static Expression emptyJoined(Expression expression) {
		if (expression instanceof Concat concat) {
			return "".equals(Condition.text(concat.getRightExpression())) ? Condition.plain(concat.getLeftExpression()) : null;
		}
		List<Expression> arguments = Condition.arguments(expression, "CONCAT", 2);
		return !arguments.isEmpty() && "".equals(Condition.text(arguments.get(1))) ? arguments.getFirst() : null;
	}

	/** {@code ts - MOD(ts, 86400) = 그날 0시} → 그날의 범위. 음수의 나머지는 방향이 달라 양수인 구간만 바꾼다. */
	private static String flooredByRemainder(Condition condition) {
		if (!(condition.left() instanceof Subtraction difference) || !condition.isEquality()) {
			return null;
		}
		Expression column = Condition.plain(difference.getLeftExpression());
		List<Expression> arguments = Condition.arguments(Condition.plain(difference.getRightExpression()), "MOD", 2);
		Long value = large(condition.right());
		Long size = arguments.isEmpty() ? null : Condition.number(arguments.get(1));
		return value == null || size == null || size <= 0 || value <= 0 || value % size != 0 || !arguments.getFirst().toString().equals(column.toString())
				|| !(column instanceof Column) || !condition.columns().isInteger(column) ? null : range(column, "=", value, value + size);
	}

	/** 밀리초 시각처럼 긴 정수까지 읽는다. 곱하고 더해도 넘치지 않는 15자리까지다. */
	private static Long large(Expression expression) {
		return expression instanceof LongValue value && value.getStringValue().matches("\\d{1,15}") ? Long.valueOf(value.getValue()) : Condition.number(expression);
	}

	/** {@code 컬럼 + 5 > 100} → {@code 컬럼 > 95} */
	private static String added(Condition condition) {
		if (!(condition.left() instanceof Addition sum) || condition.number() == null) {
			return null;
		}
		Long right = Condition.number(Condition.plain(sum.getRightExpression()));
		Long amount = right == null ? Condition.number(Condition.plain(sum.getLeftExpression())) : right;
		Expression rest = right == null ? sum.getRightExpression() : sum.getLeftExpression();
		return amount == null ? null : shifted(condition, rest, condition.operator(), condition.number() - amount);
	}

	private static String subtracted(Condition condition) {
		if (!(condition.left() instanceof Subtraction difference) || condition.number() == null) {
			return null;
		}
		Long right = Condition.number(Condition.plain(difference.getRightExpression()));
		// epoch 밀리초에서 빼는 상수는 13자리다
		Long left = large(Condition.plain(difference.getLeftExpression()));
		return right != null ? shifted(condition, difference.getLeftExpression(), condition.operator(), condition.number() + right)
				: left != null ? compare(condition, difference.getRightExpression(), Condition.FLIPPED.get(condition.operator()), left - condition.number()) : null;
	}

	private static String multiplied(Condition condition) {
		if (condition.left() instanceof Multiplication scaled && decimalScaled(condition, scaled) instanceof String unscaled) {
			return unscaled;
		}
		if (!(condition.left() instanceof Multiplication product) || large(condition.right()) == null) {
			return null;
		}
		Long right = Condition.number(Condition.plain(product.getRightExpression()));
		Long factor = right == null ? Condition.number(Condition.plain(product.getLeftExpression())) : right;
		Expression rest = right == null ? product.getRightExpression() : product.getLeftExpression();
		if (factor == null || factor <= 0) {
			return null;
		}
		long value = large(condition.right());
		return switch (condition.operator()) {
			case "=" -> value % factor == 0 ? compare(condition, rest, "=", value / factor) : null;
			case ">", "<=" -> compare(condition, rest, condition.operator(), Math.floorDiv(value, factor));
			default -> compare(condition, rest, condition.operator(), Math.ceilDiv(value, factor));
		};
	}

	/** {@code 금액 * 10 >= 999} → {@code 금액 >= 99.9}. DECIMAL과 정수에 소수를 곱하는 것은 오차가 없다. */
	private static String decimalScaled(Condition condition, Multiplication product) {
		BigDecimal right = decimal(Condition.plain(product.getRightExpression()));
		BigDecimal factor = right == null ? decimal(Condition.plain(product.getLeftExpression())) : right;
		Expression column = Condition.plain(right == null ? product.getRightExpression() : product.getLeftExpression());
		BigDecimal value = decimal(condition.right());
		boolean integer = condition.columns().isInteger(column);
		if (factor == null || factor.signum() <= 0 || value == null || !(integer || isDecimal(condition, column))) {
			return null;
		}
		return comparedToQuotient(column, integer, condition.operator(), value, factor);
	}

	/** {@code 컬럼 operator dividend / divisor}. 정수 컬럼은 경계를 정수로 올리거나 내리고, DECIMAL은 나눠떨어질 때만 쓴다. */
	private static String comparedToQuotient(Expression column, boolean integer, String operator, BigDecimal dividend, BigDecimal divisor) {
		RoundingMode mode = !integer ? RoundingMode.DOWN : operator.equals(">") || operator.equals("<=") ? RoundingMode.FLOOR : RoundingMode.CEILING;
		BigDecimal bound = dividend.divide(divisor, integer ? 0 : 12, mode);
		boolean exact = bound.multiply(divisor).compareTo(dividend) == 0;
		return !exact && (!integer || operator.equals("=")) ? null : "%s %s %s".formatted(column, operator, written(bound));
	}

	/** {@code 금액 / 10000.0 > 490} → {@code 금액 > 4900000}. 10의 거듭제곱으로 나누는 것은 자릿수만 옮긴다. */
	private static String scaledDown(Condition condition) {
		if (!(condition.left() instanceof Division division)) {
			return null;
		}
		Expression column = Condition.plain(division.getLeftExpression());
		Expression by = Condition.plain(division.getRightExpression());
		BigDecimal divisor = decimal(by);
		BigDecimal value = decimal(condition.right());
		boolean integer = condition.columns().isInteger(column);
		if (value == null || divisor == null || divisor.compareTo(BigDecimal.ONE) < 0 || !divisor.stripTrailingZeros().unscaledValue().equals(BigInteger.ONE)
				|| !(integer || isDecimal(condition, column))) {
			return null;
		}
		// PostgreSQL에서 정수끼리 나누면 버림이다. MySQL의 나눗셈은 소수 자리가 한정돼 만까지만 둔다
		if (condition.columns().isPostgres() ? integer && !(by instanceof DoubleValue) : divisor.compareTo(BigDecimal.valueOf(MAX_INTEGER_DIVISOR)) > 0) {
			return null;
		}
		return comparedToQuotient(column, integer, condition.operator(), value.multiply(divisor), BigDecimal.ONE);
	}

	/** 지수 없이 적은 숫자. MySQL에서 {@code 5e-2}는 DOUBLE이라 뺀다. 아니면 null */
	private static BigDecimal decimal(Expression expression) {
		if (expression instanceof SignedExpression signed && signed.getSign() == '-') {
			BigDecimal value = decimal(signed.getExpression());
			return value == null ? null : value.negate();
		}
		String text = expression instanceof LongValue whole ? whole.getStringValue() : expression instanceof DoubleValue fraction ? fraction.toString() : null;
		return text != null && text.matches("\\d{1,12}(\\.\\d{1,6})?") ? new BigDecimal(text) : null;
	}

	private static String written(BigDecimal value) {
		return value.signum() == 0 ? "0" : value.stripTrailingZeros().toPlainString();
	}

	private static String divided(Condition condition) {
		if (!(condition.left() instanceof Division division) || condition.number() == null) {
			return null;
		}
		Long divisor = Condition.number(Condition.plain(division.getRightExpression()));
		if (divisor == null || divisor <= 0) {
			return null;
		}
		Expression dividend = Condition.plain(division.getLeftExpression());
		if (isInteger(condition, dividend)) {
			return divisor > MAX_BUCKET ? null : condition.columns().isPostgres() ? bucket(condition, dividend, divisor)
					: compare(condition, dividend, condition.operator(), condition.number() * divisor);
		}
		// DECIMAL의 나눗셈은 소수 자리를 늘려 계산한다. 만으로 나누는 것은 자릿수만 옮겨 오차가 없다
		return isDecimal(condition, dividend) && (divisor <= MAX_DIVISOR || divisor == 10_000)
				? "%s %s %d".formatted(dividend, condition.operator(), condition.number() * divisor) : null;
	}

	/** {@code 컬럼 / 1024 > 48.8} → {@code 컬럼 > 49971}. 몫이 경계에 1/10000보다 가까울 수 있으면 나눗셈의 반올림 때문에 결과가 달라질 수 있어 두지 않는다. */
	private static String dividedToDecimal(Condition condition) {
		if (!(condition.left() instanceof Division division) || !(condition.right() instanceof DoubleValue decimal) || condition.columns().isPostgres()
				|| !condition.operator().matches("[<>]=?")) {
			return null;
		}
		Long divisor = Condition.number(Condition.plain(division.getRightExpression()));
		Expression column = Condition.plain(division.getLeftExpression());
		BigDecimal bound = new BigDecimal(decimal.toString());
		if (divisor == null || divisor <= 0 || divisor > MAX_INTEGER_DIVISOR || bound.scale() > 4 || !condition.columns().isInteger(column)) {
			return null;
		}
		BigDecimal product = bound.multiply(BigDecimal.valueOf(divisor));
		BigDecimal fraction = product.subtract(product.setScale(0, RoundingMode.FLOOR));
		BigDecimal gap = fraction.min(BigDecimal.ONE.subtract(fraction));
		if (fraction.signum() != 0 && gap.multiply(BigDecimal.valueOf(10_000)).compareTo(BigDecimal.valueOf(divisor)) < 0) {
			return null;
		}
		boolean floor = condition.operator().equals(">") || condition.operator().equals("<=");
		return "%s %s %s".formatted(column, condition.operator(), product.setScale(0, floor ? RoundingMode.FLOOR : RoundingMode.CEILING).toPlainString());
	}

	private static String integerDivided(Condition condition) {
		Long divisor = condition.left() instanceof IntegerDivision division ? Condition.number(Condition.plain(division.getRightExpression())) : null;
		return divisor == null || divisor <= 0 || condition.number() == null ? null
				: bucket(condition, ((IntegerDivision) condition.left()).getLeftExpression(), divisor);
	}

	/** 소수점을 버린 나눗셈. 0쪽으로 버리므로 몫이 1 이상일 때만 한 구간이다. */
	private static String bucket(Condition condition, Expression column, long divisor) {
		if (condition.number() < 1 || !isInteger(condition, column)) {
			return null;
		}
		long from = condition.number() * divisor;
		Expression plain = Condition.plain(column);
		// (ts + 32400)처럼 더하거나 뺀 값은 경계 쪽으로 옮겨야 범위가 컬럼에 걸린다
		if (plain instanceof Addition || plain instanceof Subtraction) {
			BinaryExpression shifted = (BinaryExpression) plain;
			Long amount = Condition.number(Condition.plain(shifted.getRightExpression()));
			if (amount != null && isInteger(condition, shifted.getLeftExpression())) {
				from -= plain instanceof Addition ? amount : -amount;
				plain = Condition.plain(shifted.getLeftExpression());
			}
		}
		return range(plain, condition.operator(), from, from + divisor);
	}

	private static String range(Expression column, String operator, long from, long until) {
		return switch (operator) {
			case "=" -> "%s >= %d AND %s < %d".formatted(column, from, column, until);
			case ">" -> column + " >= " + until;
			case ">=" -> column + " >= " + from;
			case "<" -> column + " < " + from;
			default -> column + " < " + until;
		};
	}

	private static String floored(Condition condition) {
		List<Expression> arguments = condition.arguments("FLOOR", 1);
		if (arguments.isEmpty() || condition.number() == null) {
			return null;
		}
		if (isDecimal(condition, arguments.getFirst())) {
			return range(arguments.getFirst(), condition.operator(), condition.number(), condition.number() + 1);
		}
		Long divisor = arguments.getFirst() instanceof Division division ? Condition.number(Condition.plain(division.getRightExpression())) : null;
		return divisor == null || divisor <= 0 || divisor > MAX_BUCKET ? null
				: bucket(condition, ((Division) arguments.getFirst()).getLeftExpression(), divisor);
	}

	/** {@code CEIL(컬럼) = 3}은 2보다 크고 3 이하다. */
	private static String ceiled(Condition condition) {
		List<Expression> arguments = condition.arguments("CEIL", 1).isEmpty() ? condition.arguments("CEILING", 1) : condition.arguments("CEIL", 1);
		if (arguments.isEmpty() || condition.number() == null) {
			return null;
		}
		Expression column = arguments.getFirst();
		long divisor = 1;
		if (column instanceof Division division && !condition.columns().isPostgres() && Condition.number(Condition.plain(division.getRightExpression())) instanceof Long by
				&& by > 0 && by <= MAX_DIVISOR && isInteger(condition, division.getLeftExpression())) {
			column = division.getLeftExpression();
			divisor = by;
		}
		else if (!isDecimal(condition, column)) {
			return null;
		}
		long above = (condition.number() - 1) * divisor;
		long to = condition.number() * divisor;
		return switch (condition.operator()) {
			case "=" -> "%s > %d AND %s <= %d".formatted(column, above, column, to);
			case ">" -> column + " > " + to;
			case ">=" -> column + " > " + above;
			case "<" -> column + " <= " + above;
			default -> column + " <= " + to;
		};
	}

	private static String truncated(Condition condition) {
		List<Expression> arguments = condition.arguments("TRUNCATE", 2).isEmpty() ? condition.arguments("TRUNC", 2) : condition.arguments("TRUNCATE", 2);
		Expression column = arguments.isEmpty() ? condition.arguments("TRUNC", 1).stream().findFirst().orElse(null)
				: Long.valueOf(0).equals(Condition.number(arguments.get(1))) ? arguments.getFirst() : null;
		return column == null || !isDecimal(condition, column) || condition.number() == null || condition.number() < 1 ? null
				: range(column, condition.operator(), condition.number(), condition.number() + 1);
	}

	/** {@code ROUND(금액) = 100} → {@code 금액 >= 99.5 AND 금액 < 100.5}. DECIMAL은 0에서 먼 쪽으로 반올림하므로 양수만 바꾼다. */
	private static String rounded(Condition condition) {
		List<Expression> arguments = condition.arguments("ROUND", 1);
		List<Expression> tens = condition.arguments("ROUND", 2);
		Long digits = tens.isEmpty() ? null : Condition.number(tens.get(1));
		Long value = condition.number();
		if (value == null || value < 1) {
			return null;
		}
		Expression column;
		String below;
		String above;
		if (!arguments.isEmpty() && isDecimal(condition, arguments.getFirst())) {
			column = arguments.getFirst();
			below = (value - 1) + ".5";
			above = value + ".5";
		}
		// ROUND(금액, -6) = 5000000은 4500000 이상 5500000 미만이다
		else if (digits != null && digits <= -1 && digits >= -9 && (isDecimal(condition, tens.getFirst()) || condition.columns().isInteger(tens.getFirst()))) {
			long half = 5;
			for (long i = -1; i > digits; i--) {
				half *= 10;
			}
			if (value % (half * 2) != 0) {
				return null;
			}
			column = tens.getFirst();
			below = String.valueOf(value - half);
			above = String.valueOf(value + half);
		}
		else {
			return null;
		}
		return switch (condition.operator()) {
			case "=" -> "%s >= %s AND %s < %s".formatted(column, below, column, above);
			case ">" -> column + " >= " + above;
			case ">=" -> column + " >= " + below;
			case "<" -> column + " < " + below;
			default -> column + " < " + above;
		};
	}

	/** {@code ABS(컬럼 - 100) <= 5} → {@code 컬럼 >= 95 AND 컬럼 <= 105} */
	private static String absolute(Condition condition) {
		List<Expression> arguments = condition.arguments("ABS", 1);
		BigDecimal bound = decimal(condition.right());
		if (arguments.isEmpty() || bound == null || bound.signum() <= 0) {
			return null;
		}
		Expression inner = arguments.getFirst();
		BigDecimal middle = inner instanceof Subtraction difference ? decimal(Condition.plain(difference.getRightExpression())) : BigDecimal.ZERO;
		Expression column = inner instanceof Subtraction difference ? difference.getLeftExpression() : inner;
		if (middle == null || !(isInteger(condition, column) || isDecimal(condition, column))) {
			return null;
		}
		String low = written(middle.subtract(bound));
		String high = written(middle.add(bound));
		return switch (condition.operator()) {
			case "=" -> "%s IN (%s, %s)".formatted(column, low, high);
			case "<", "<=" -> "%s %s %s AND %s %s %s".formatted(column, Condition.FLIPPED.get(condition.operator()), low, column, condition.operator(), high);
			default -> "(%s %s %s OR %s %s %s)".formatted(column, Condition.FLIPPED.get(condition.operator()), low, column, condition.operator(), high);
		};
	}

	private static String negated(Condition condition) {
		return condition.left() instanceof SignedExpression signed && signed.getSign() == '-' && condition.number() != null
				? compare(condition, signed.getExpression(), Condition.FLIPPED.get(condition.operator()), -condition.number()) : null;
	}

	private static String signed(Condition condition) {
		List<Expression> arguments = condition.arguments("SIGN", 1);
		if (arguments.isEmpty() || !condition.isEquality() || condition.number() == null || Math.abs(condition.number()) > 1
				|| !(isInteger(condition, arguments.getFirst()) || isDecimal(condition, arguments.getFirst()))) {
			return null;
		}
		return arguments.getFirst() + (condition.number() == 0 ? " = 0" : condition.number() > 0 ? " > 0" : " < 0");
	}

	/** {@code GREATEST(a, b) <= 10}은 둘 다 10 이하라는 뜻이다. PostgreSQL은 NULL을 건너뛰어 뜻이 다르다. */
	private static String greatest(Condition condition) {
		List<Expression> pair = condition.arguments("GREATEST", 2);
		// GREATEST(a, 값) = a는 a >= 값이다. NULL이면 두 식 모두 참이 아니다
		if (!pair.isEmpty() && condition.isEquality() && condition.right() instanceof Column column) {
			boolean first = pair.get(0).toString().equals(column.toString());
			Expression other = first ? pair.get(1) : pair.get(1).toString().equals(column.toString()) ? pair.get(0) : null;
			boolean comparable = other != null && (condition.columns().isInteger(column) && Condition.number(other) != null
					|| condition.columns().isTime(column) && other instanceof DateTimeLiteralExpression);
			return comparable ? column + " >= " + other : null;
		}
		return condition.operator().startsWith("<") ? each(condition, condition.arguments("GREATEST", 2)) : null;
	}

	private static String least(Condition condition) {
		return condition.operator().startsWith(">") ? each(condition, condition.arguments("LEAST", 2)) : null;
	}

	private static String each(Condition condition, List<Expression> arguments) {
		boolean usable = !arguments.isEmpty() && !condition.columns().isPostgres() && condition.number() != null
				&& arguments.stream().allMatch(each -> each instanceof Column && condition.columns().isInteger(each));
		return !usable ? null : "%s %s %s AND %s %s %s".formatted(arguments.get(0), condition.operator(), condition.right(), arguments.get(1), condition.operator(), condition.right());
	}

	/** {@code CAST(id AS CHAR) = '41'}, {@code id::text = '41'}, {@code CONCAT(id, '') = '41'} */
	private static String writtenAsText(Condition condition) {
		Expression column = switch (condition.left()) {
			case CastExpression cast when cast.getColDataType() != null && cast.getColDataType().getDataType().matches("(?i)char|text|varchar|character varying") -> cast.getLeftExpression();
			case TranscodingFunction convert -> Condition.converted(convert, "CHAR");
			case Concat concat when "".equals(Condition.text(concat.getRightExpression())) -> concat.getLeftExpression();
			default -> condition.arguments("CONCAT", 2).stream().skip(1).allMatch(each -> "".equals(Condition.text(each)))
					? condition.arguments("CONCAT", 2).stream().findFirst().orElse(null) : null;
		};
		return column != null && condition.isEquality() && condition.columns().isInteger(Condition.plain(column)) && isWholeNumber(condition.text())
				? Condition.plain(column) + " = " + condition.text() : null;
	}

	/** 0으로 채운 번호. 자릿수를 넘어 잘린 값은 0으로 시작할 수 없으므로, 0으로 시작할 때만 한 값이다. */
	private static String padded(Condition condition) {
		List<Expression> arguments = condition.arguments("LPAD", 3);
		String text = condition.text();
		if (arguments.isEmpty() || !condition.isEquality() || text == null || !text.matches("0\\d{1,11}") || !"0".equals(Condition.text(arguments.get(2)))
				&& !Long.valueOf(0).equals(Condition.number(arguments.get(2))) || !Long.valueOf(text.length()).equals(Condition.number(arguments.get(1)))) {
			return null;
		}
		Expression column = arguments.getFirst() instanceof CastExpression cast ? Condition.plain(cast.getLeftExpression()) : arguments.getFirst();
		return condition.columns().isInteger(column) ? column + " = " + Long.parseLong(text) : null;
	}

	private static String formatted(Condition condition) {
		List<Expression> arguments = condition.arguments("FORMAT", 2);
		String text = condition.text();
		return !arguments.isEmpty() && condition.isEquality() && text != null && text.matches("[1-9]\\d{0,2}(,\\d{3}){0,3}")
				&& Long.valueOf(0).equals(Condition.number(arguments.get(1))) && condition.columns().isInteger(arguments.getFirst())
						? arguments.getFirst() + " = " + text.replace(",", "") : null;
	}

	private static String castToNumber(Condition condition) {
		return condition.left() instanceof CastExpression cast && cast.getColDataType() != null && condition.number() != null
				&& cast.getColDataType().getDataType().matches(condition.columns().isPostgres() ? "(?i)numeric|decimal|bigint|int8" : "(?i)signed")
				&& (condition.columns().isPostgres() || condition.isEquality() && condition.number() >= 0)
				&& cast.getColDataType().getArgumentsStringList() == null
						? compare(condition, cast.getLeftExpression(), condition.operator(), condition.number()) : null;
	}

	/** {@code INET_NTOA(ip) = '10.0.0.1'} → {@code ip = INET_ATON('10.0.0.1')} */
	private static String address(Condition condition) {
		List<Expression> arguments = condition.arguments("INET_NTOA", 1);
		return !arguments.isEmpty() && condition.isEquality() && condition.columns().isInteger(arguments.getFirst()) && condition.text() != null
				&& condition.text().matches("(?:(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(?:\\.|$)){4}(?<!\\.)")
						? "%s = INET_ATON('%s')".formatted(arguments.getFirst(), condition.text()) : null;
	}

	/** 더하고 빼기는 DECIMAL에서도 오차가 없다. */
	private static String shifted(Condition condition, Expression column, String operator, long value) {
		return isDecimal(condition, Condition.plain(column)) ? "%s %s %d".formatted(Condition.plain(column), operator, value) : compare(condition, column, operator, value);
	}

	private static String compare(Condition condition, Expression column, String operator, long value) {
		return isInteger(condition, column) ? "%s %s %d".formatted(Condition.plain(column), operator, value) : null;
	}

	/** 정수 컬럼 하나를 정수로 더하고 빼고 곱한 식인지 */
	private static boolean isInteger(Condition condition, Expression expression) {
		Expression plain = Condition.plain(expression);
		return plain instanceof BinaryExpression both && (both instanceof Addition || both instanceof Subtraction || both instanceof Multiplication)
				? isInteger(condition, both.getLeftExpression()) && Condition.number(Condition.plain(both.getRightExpression())) != null
						|| isInteger(condition, both.getRightExpression()) && Condition.number(Condition.plain(both.getLeftExpression())) != null
				: condition.columns().isInteger(plain);
	}

	private static boolean isDecimal(Condition condition, Expression expression) {
		return "decimal".equals(condition.columns().type(expression));
	}

	static boolean isWholeNumber(String text) {
		return text != null && text.matches("0|-?[1-9]\\d{0,11}");
	}

}
