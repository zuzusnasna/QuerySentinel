package com.querysentinel.advisor;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.CaseExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Column;

/** 인덱스를 못 쓰는 조건을, 뜻이 똑같고 컬럼이 그대로 드러나는 조건으로 바꿔 알려 주는 힌트. 모델은 날짜 계산과 경계를 자주 틀린다. */
final class LlmExactHints {

	private static final Set<String> COMPARISONS = Set.of("<", "<=", ">", ">=", "=");

	/** 달과 해는 말일 때문에 옮기면 뜻이 달라질 수 있어 뺀다. */
	private static final String FIXED_UNIT = "SECOND|MINUTE|HOUR|DAY|WEEK";

	private static final String FIXED_INTERVAL = "(INTERVAL \\d+ (?:" + FIXED_UNIT + "))";

	private static final Pattern DATE_SHIFT = Pattern.compile(
			"DATE_(ADD|SUB)\\(([\\w.`]+), " + FIXED_INTERVAL + "\\)|([\\w.`]+) ([+-]) " + FIXED_INTERVAL, Pattern.CASE_INSENSITIVE);

	/** 특수 문자가 없는 접두사만 LIKE와 뜻이 같다. */
	private static final Pattern ANCHORED = Pattern.compile("\\^([A-Za-z0-9 -]+)");

	private LlmExactHints() {
	}

	static void add(Expression where, Set<String> hints) {
		if (where instanceof AndExpression and) {
			add(and.getLeftExpression(), hints);
			add(and.getRightExpression(), hints);
			return;
		}
		if (where instanceof ParenthesedExpressionList<?> group && group.size() == 1) {
			add(group.get(0), hints);
			return;
		}
		if (chosen(where) instanceof Expression condition) {
			hints.add(sentence(where, condition instanceof OrExpression ? "(" + condition + ")" : condition.toString(), "condition"));
			return;
		}
		String same = same(where);
		if (same != null) {
			hints.add(sentence(where, same, where instanceof LikeExpression ? "pattern" : "date"));
		}
	}

	/** 뜻이 같은 조건. 바꿀 것이 없으면 null */
	static String same(Expression where) {
		return switch (where) {
			case InExpression in -> dateList(in);
			case LikeExpression like -> anchoredRegex(like);
			case BinaryExpression comparison when LlmTimeHints.bare(comparison) != null -> LlmTimeHints.bare(comparison);
			case BinaryExpression comparison when LlmTimeHints.week(comparison) != null -> LlmTimeHints.week(comparison);
			case Between between -> LlmTimeHints.bare(between);
			case BinaryExpression comparison -> comparison.getLeftExpression() instanceof Function ? elapsed(comparison, shifted(comparison)) : shifted(comparison);
			case null, default -> null;
		};
	}

	/** {@code CASE WHEN 조건 THEN a ELSE b END = a}는 조건 그 자체다. 조건이 NULL이어도 둘 다 그 행을 뺀다. */
	private static Expression chosen(Expression where) {
		if (!(where instanceof EqualsTo equals)) {
			return null;
		}
		Expression left = equals.getLeftExpression() instanceof ParenthesedExpressionList<?> group && group.size() == 1 ? group.get(0) : equals.getLeftExpression();
		if (!(left instanceof CaseExpression choice) || choice.getSwitchExpression() != null || choice.getWhenClauses().size() != 1) {
			return null;
		}
		Expression then = choice.getWhenClauses().getFirst().getThenExpression();
		Expression other = choice.getElseExpression();
		boolean constants = Stream.of(then, equals.getRightExpression(), other == null ? then : other)
			.allMatch(value -> value instanceof StringValue || value instanceof LongValue);
		return constants && then.toString().equals(equals.getRightExpression().toString()) && (other == null || then.getClass() == other.getClass() && !then.toString().equalsIgnoreCase(other.toString()))
				? choice.getWhenClauses().getFirst().getWhenExpression() : null;
	}

	static String sentence(Expression condition, String same, String part) {
		return "The condition %s is exactly the same as %s. REWRITE it to that, copied as it is, and keep everything else; do not work out the %s yourself."
			.formatted(condition, same, part);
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

}
