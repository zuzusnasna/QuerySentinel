package com.querysentinel.advisor;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExtractExpression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.operators.relational.Between;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;

/** AND로 나란히 쓴 {@code YEAR(c) = 2026 AND MONTH(c) = 3}을 한 구간으로 합친다. 하나씩은 구간이 아니라서 따로 고칠 수 없다. */
final class TimePartPairs {

	private record Part(String unit, Expression source, Expression condition, String operator, Expression value) {
	}

	/** @param parts 합친 원래 조건들. 빼고 merged를 넣으면 된다 */
	record Merged(List<Expression> parts, String merged) {
	}

	private TimePartPairs() {
	}

	static List<Merged> find(List<Expression> conditions, Condition.Columns columns) {
		Map<String, List<Part>> bySource = new LinkedHashMap<>();
		for (Expression each : conditions) {
			for (Part part : parts(Condition.plain(each), each)) {
				bySource.computeIfAbsent(part.source().toString(), key -> new ArrayList<>()).add(part);
			}
		}
		List<Merged> found = new ArrayList<>();
		bySource.values().forEach(parts -> {
			Merged merged = merge(parts, columns);
			if (merged != null) {
				found.add(merged);
			}
		});
		return found;
	}

	private static Merged merge(List<Part> parts, Condition.Columns columns) {
		Part year = equality(parts, "YEAR");
		Part day = equality(parts, "DATE");
		Part hour = equality(parts, "HOUR");
		if (day != null && hour != null && Condition.text(day.value()) instanceof String text && text.matches("\\d{4}-\\d{2}-\\d{2}") && Condition.number(hour.value()) instanceof Long at && at >= 0 && at < 24) {
			return merged(List.of(day, hour), TimeConditions.of(text.replace("-", "") + "%02d".formatted(at)), columns);
		}
		if (year == null || !(Condition.number(year.value()) instanceof Long number) || number < 1000 || number > 9998) {
			return null;
		}
		List<Part> months = parts.stream().filter(part -> part.unit().equals("MONTH") || part.unit().equals("QUARTER")).toList();
		BitSet allowed = months(months);
		if (allowed == null || allowed.isEmpty() || allowed.nextSetBit(allowed.nextClearBit(allowed.nextSetBit(1))) >= 0) {
			return null;
		}
		int first = allowed.nextSetBit(1);
		List<Part> used = new ArrayList<>(List.of(year));
		used.addAll(months);
		Part date = equality(parts, "DAY");
		if (date != null && allowed.cardinality() == 1 && Condition.number(date.value()) instanceof Long of && of >= 1 && of <= 31) {
			used.add(date);
			return merged(used, TimeConditions.of("%d%02d%02d".formatted(number, first, of)), columns);
		}
		return merged(used, new TimeConditions.Period(LocalDateTime.of(number.intValue(), first, 1, 0, 0), ChronoUnit.MONTHS, allowed.cardinality()), columns);
	}

	private static Merged merged(List<Part> parts, TimeConditions.Period period, Condition.Columns columns) {
		String range = period == null ? null : TimeConditions.range(new Condition(parts.getFirst().source(), "=", parts.getFirst().value(), columns), parts.getFirst().source(), period);
		return range == null ? null : new Merged(parts.stream().map(Part::condition).distinct().toList(), range);
	}

	private static Part equality(List<Part> parts, String unit) {
		List<Part> found = parts.stream().filter(part -> part.unit().equals(unit) && part.operator().equals("=")).toList();
		return found.size() == 1 ? found.getFirst() : null;
	}

	/** 조건을 모두 만족하는 달. 알 수 없는 조건이 있으면 null */
	private static BitSet months(List<Part> parts) {
		BitSet allowed = new BitSet();
		allowed.set(1, 13);
		if (parts.isEmpty()) {
			return null;
		}
		for (Part part : parts) {
			BitSet each = new BitSet();
			int size = part.unit().equals("QUARTER") ? 3 : 1;
			for (int month = 1; month <= 12; month++) {
				Boolean holds = holds((month + size - 1) / size, part);
				if (holds == null) {
					return null;
				}
				each.set(month, holds);
			}
			allowed.and(each);
		}
		return allowed;
	}

	private static Boolean holds(long value, Part part) {
		if (part.operator().equals("IN")) {
			return ((ParenthesedExpressionList<?>) part.value()).stream().allMatch(each -> Condition.number(each) != null)
					? Boolean.valueOf(((ParenthesedExpressionList<?>) part.value()).stream().anyMatch(each -> Condition.number(each) == value)) : null;
		}
		Long other = Condition.number(part.value());
		return other == null ? null : switch (part.operator()) {
			case "=" -> value == other;
			case "<" -> value < other;
			case "<=" -> value <= other;
			case ">" -> value > other;
			default -> value >= other;
		};
	}

	private static List<Part> parts(Expression plain, Expression whole) {
		if (plain instanceof Between between && !between.isNot()) {
			Part from = part(between.getLeftExpression(), whole, ">=", between.getBetweenExpressionStart());
			Part to = part(between.getLeftExpression(), whole, "<=", between.getBetweenExpressionEnd());
			return from == null || to == null ? List.of() : List.of(from, to);
		}
		if (plain instanceof InExpression in && !in.isNot() && in.getRightExpression() instanceof ParenthesedExpressionList<?> values) {
			Part list = part(in.getLeftExpression(), whole, "IN", values);
			return list == null ? List.of() : List.of(list);
		}
		if (!(plain instanceof BinaryExpression comparison) || !Condition.FLIPPED.containsKey(comparison.getStringExpression())) {
			return List.of();
		}
		Part part = part(comparison.getLeftExpression(), whole, comparison.getStringExpression(), comparison.getRightExpression());
		return part == null ? List.of() : List.of(part);
	}

	private static Part part(Expression left, Expression whole, String operator, Expression value) {
		Expression plain = Condition.plain(left);
		if (plain instanceof ExtractExpression extract && extract.getName() != null && extract.getName().toUpperCase(Locale.ROOT).matches("YEAR|MONTH|DAY|QUARTER|HOUR")) {
			return new Part(extract.getName().toUpperCase(Locale.ROOT), Condition.plain(extract.getExpression()), whole, operator, Condition.plain(value));
		}
		if (!(plain instanceof Function function) || function.getParameters() == null || function.getParameters().size() > 2) {
			return null;
		}
		String name = function.getName().toUpperCase(Locale.ROOT);
		if (name.equals("DATE_PART") && function.getParameters().size() == 2 && Condition.text(function.getParameters().get(0)) instanceof String unit
				&& unit.toUpperCase(Locale.ROOT).matches("YEAR|MONTH|DAY|QUARTER|HOUR")) {
			return new Part(unit.toUpperCase(Locale.ROOT), Condition.plain(function.getParameters().get(1)), whole, operator, Condition.plain(value));
		}
		return function.getParameters().size() == 1 && name.matches("YEAR|MONTH|DAY|DAYOFMONTH|QUARTER|HOUR|DATE")
				? new Part(name.replace("DAYOFMONTH", "DAY"), Condition.plain(function.getParameters().get(0)), whole, operator, Condition.plain(value)) : null;
	}

}
