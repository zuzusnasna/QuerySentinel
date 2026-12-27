package com.querysentinel.advisor;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.sf.jsqlparser.expression.CastExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.operators.arithmetic.Concat;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.schema.Column;

/** 글자를 자르거나 잇거나 바꿔 비교하는 조건. */
final class TextConditions {

	private static final Pattern UUID = Pattern.compile("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");

	static final List<Function<Condition, String>> RULES = List.of(TextConditions::firstLetters, TextConditions::startsAt, TextConditions::comparedByFunction,
			TextConditions::sameIgnoringCase, TextConditions::withoutLetters, TextConditions::joinedWithConstant, TextConditions::inList, TextConditions::fieldOf,
			TextConditions::firstPart, TextConditions::emptyLength, TextConditions::binaryAsText, TextConditions::uuidAsText, TextConditions::numberAndText, TextConditions::splitAndJoined);

	private TextConditions() {
	}

	// shortcut: 'ß'와 'ss'처럼 글자 수가 다른데 같다고 보는 콜레이션에서는 LIKE가 그런 행을 빼먹는다. 문제가 되면 ci 컬럼을 뺀다
	/** {@code LEFT(code, 2) = 'AB'}, {@code SUBSTRING(code, 1, 2) = 'AB'} → {@code code LIKE 'AB%'} */
	private static String firstLetters(Condition condition) {
		List<Expression> left = condition.arguments("LEFT", 2);
		if (left.isEmpty()) {
			left = Stream.of("SUBSTRING", "SUBSTR", "MID").map(name -> condition.arguments(name, 3)).filter(each -> !each.isEmpty()).findFirst().orElse(List.of());
			if (left.isEmpty() || !Long.valueOf(1).equals(Condition.number(left.get(1)))) {
				return null;
			}
			left = List.of(left.get(0), left.get(2));
		}
		String text = condition.text();
		// PostgreSQL의 char도 빈칸 없는 앞부분은 LIKE가 같은 행을 고른다
		boolean searchable = isSearchable(condition, left.getFirst()) || "char".equals(condition.columns().type(left.getFirst())) && text != null && !text.contains(" ");
		return condition.isEquality() && searchable && isSafe(text) && Long.valueOf(text.length()).equals(Condition.number(left.get(1)))
				? left.getFirst() + " LIKE '" + escaped(text) + "%'" : null;
	}

	/**
	 * {@code CONCAT(code, '-', tier) LIKE 'K01_-%'} → {@code code LIKE 'K01%' AND 원래 조건}. code가 앞부분보다 짧으면 그 자리에는
	 * 구분자가 오는데, 앞부분에는 구분자 글자가 없어 일치할 수 없다. 원래 조건을 남기므로 고르는 행이 늘지 않는다.
	 */
	static String joinedPrefix(LikeExpression like, Condition.Columns columns) {
		if (like.isNot() || like.getEscape() != null || like.getLikeKeyWord() != LikeExpression.KeyWord.LIKE
				|| !(like.getLeftExpression() instanceof net.sf.jsqlparser.expression.Function joined) || !joined.getName().equalsIgnoreCase("CONCAT")
				|| joined.getParameters() == null || joined.getParameters().size() < 2
				|| !(joined.getParameters().get(0) instanceof Column column) || !isSearchable(columns, column)
				|| !(like.getRightExpression() instanceof net.sf.jsqlparser.expression.StringValue pattern)
				// COLLATE를 적은 식이 섞이면 이은 값이 code보다 느슨하게 비교할 수 있다
				|| !joined.getParameters().stream().allMatch(each -> each instanceof Column
						|| each instanceof net.sf.jsqlparser.expression.StringValue literal && literal.getPrefix() == null)) {
			return null;
		}
		String separator = Condition.text((Expression) joined.getParameters().get(1));
		Matcher start = Pattern.compile("([A-Za-z0-9]+).*").matcher(pattern.getValue());
		return separator != null && separator.matches("[-_:/|.#].*") && start.matches()
				? column + " LIKE '" + start.group(1) + "%' AND " + like : null;
	}

	/** {@code LOCATE('AB', code) = 1} */
	private static String startsAt(Condition condition) {
		if (!condition.isEquality() || !Long.valueOf(1).equals(condition.number())) {
			return null;
		}
		List<Expression> found = condition.arguments("LOCATE", 2);
		Expression column = found.isEmpty() ? null : found.get(1);
		Expression searched = found.isEmpty() ? null : found.get(0);
		if (condition.left() instanceof net.sf.jsqlparser.expression.Function position && "POSITION".equalsIgnoreCase(position.getName())
				&& position.getNamedParameters() != null && position.getNamedParameters().size() == 2) {
			searched = position.getNamedParameters().get(0);
			column = position.getNamedParameters().get(1);
		}
		for (String name : List.of("INSTR", "STRPOS")) {
			List<Expression> arguments = condition.arguments(name, 2);
			if (!arguments.isEmpty()) {
				column = arguments.get(0);
				searched = arguments.get(1);
			}
		}
		return column != null && isSearchable(condition, column) && isSafe(Condition.text(searched))
				? column + " LIKE '" + escaped(Condition.text(searched)) + "%'" : null;
	}

	private static String comparedByFunction(Condition condition) {
		List<Expression> arguments = condition.arguments("STRCMP", 2);
		return !arguments.isEmpty() && condition.isEquality() && Long.valueOf(0).equals(condition.number()) && condition.columns().isText(arguments.get(0))
				&& Condition.text(arguments.get(1)) != null ? arguments.get(0) + " = " + arguments.get(1) : null;
	}

	/** 대소문자를 가리지 않는 컬럼은 LOWER나 UPPER로 감싸도 비교 결과가 같다. */
	private static String sameIgnoringCase(Condition condition) {
		Expression column = cased(condition);
		// CONCAT은 늘 문자열이다. 숫자를 내는 식이면 =가 컬럼을 숫자로 바꿔 읽는다
		boolean text = condition.text() != null || condition.right() instanceof net.sf.jsqlparser.expression.Function built
				&& built.getName().equalsIgnoreCase("CONCAT") && isPlainText(built);
		return column != null && condition.isEquality() && text && condition.columns().ignoresCase(column) ? column + " = " + condition.right() : null;
	}

	/** 적은 글자와 정수를 CONCAT·UPPER·LOWER로만 만든 값. BINARY나 COLLATE, UNHEX가 섞이면 대소문자를 가리는 비교가 된다. */
	private static boolean isPlainText(Expression value) {
		if (value instanceof net.sf.jsqlparser.expression.StringValue text) {
			return text.getPrefix() == null;
		}
		return value instanceof net.sf.jsqlparser.expression.LongValue || value instanceof net.sf.jsqlparser.expression.Function made
				&& made.getName().toUpperCase(java.util.Locale.ROOT).matches("CONCAT|UPPER|LOWER") && made.getParameters() != null
				&& made.getParameters().stream().allMatch(TextConditions::isPlainText);
	}

	/** 숫자와 기호뿐인 값은 LOWER나 UPPER로 바뀌지 않는다. */
	private static String withoutLetters(Condition condition) {
		Expression column = cased(condition);
		return column != null && condition.isEquality() && condition.columns().isText(column) && condition.text() != null && condition.text().matches("[0-9.:+-]*[0-9]")
				? column + " = " + condition.right() : null;
	}

	private static Expression cased(Condition condition) {
		return Stream.of("LOWER", "UPPER", "LCASE", "UCASE").map(name -> condition.arguments(name, 1)).filter(each -> !each.isEmpty()).map(List::getFirst)
			.filter(Column.class::isInstance).findFirst().orElse(null);
	}

	/** {@code CONCAT('ORD-', code) = 'ORD-17'}, {@code code || '-X' = '17-X'} */
	private static String joinedWithConstant(Condition condition) {
		List<Expression> parts = condition.left() instanceof Concat concat ? List.of(Condition.plain(concat.getLeftExpression()), Condition.plain(concat.getRightExpression()))
				: condition.arguments("CONCAT", 2);
		String text = condition.text();
		if (parts.isEmpty() || !condition.isEquality() || !isSafe(text)) {
			return null;
		}
		String before = Condition.text(parts.get(0));
		String after = Condition.text(parts.get(1));
		Expression column = before == null ? parts.get(0) : parts.get(1);
		// 빈 글자를 붙인 것은 값이 그대로다
		if (("".equals(before) || "".equals(after)) && isSearchable(condition, column)) {
			return column + " = '" + text + "'";
		}
		// 뒤에 붙인 글자를 떼면, 뒤의 빈칸을 무시하는 MySQL 컬럼에서는 'AB '도 같아진다
		boolean suffix = after != null && (condition.columns().isPostgres() || condition.columns().isInteger(column));
		boolean fits = before != null ? text.startsWith(before) : suffix && text.endsWith(after);
		String rest = !fits ? "" : before != null ? text.substring(before.length()) : text.substring(0, text.length() - after.length());
		if (rest.isEmpty()) {
			return null;
		}
		return condition.columns().isInteger(column) ? NumberConditions.isWholeNumber(rest) ? column + " = " + rest : null
				: isSearchable(condition, column) && rest.equals(rest.strip()) ? column + " = '" + rest + "'" : null;
	}

	/** {@code FIND_IN_SET(status, 'a,b') > 0}, {@code INSTR(',1,2,', CONCAT(',', id, ',')) > 0} */
	private static String inList(Condition condition) {
		boolean found = condition.operator().equals(">") && Long.valueOf(0).equals(condition.number()) || condition.operator().equals(">=") && Long.valueOf(1).equals(condition.number());
		List<Expression> set = condition.arguments("FIND_IN_SET", 2);
		return !found || set.isEmpty() || Condition.text(set.get(1)) == null ? null : list(condition, set.get(0), List.of(Condition.text(set.get(1)).split(",", -1)));
	}

	private static String fieldOf(Condition condition) {
		boolean found = condition.operator().equals(">") && Long.valueOf(0).equals(condition.number());
		if (!found || !(condition.left() instanceof net.sf.jsqlparser.expression.Function field) || !"FIELD".equalsIgnoreCase(field.getName())
				|| field.getParameters() == null || field.getParameters().size() < 2) {
			return null;
		}
		List<Expression> arguments = condition.arguments("FIELD", field.getParameters().size());
		boolean texts = condition.columns().isText(arguments.getFirst());
		List<Expression> values = arguments.subList(1, arguments.size());
		return values.stream().allMatch(each -> texts ? Condition.text(each) != null : Condition.number(each) != null) && (texts || condition.columns().isInteger(arguments.getFirst()))
				? arguments.getFirst() + " IN (" + values.stream().map(Object::toString).collect(Collectors.joining(", ")) + ")" + kept(condition, texts) : null;
	}

	private static String list(Condition condition, Expression column, List<String> values) {
		boolean integer = condition.columns().isInteger(column);
		if (!integer && !condition.columns().isText(column) || !values.stream().allMatch(value -> integer ? NumberConditions.isWholeNumber(value) : isSafe(value))) {
			return null;
		}
		Set<String> unique = new LinkedHashSet<>(values);
		return column + " IN (" + unique.stream().map(value -> integer ? value : "'" + value + "'").collect(Collectors.joining(", ")) + ")" + kept(condition, !integer);
	}

	/** 글자 컬럼은 뒤의 빈칸을 보는 방식이 함수와 IN이 다를 수 있어, 원래 조건도 남긴다. */
	private static String kept(Condition condition, boolean texts) {
		return texts ? " AND %s %s %s".formatted(condition.left(), condition.operator(), condition.right()) : "";
	}

	/** 구분자 앞부분이 같으면 그 글자로 시작한다. 원래 조건은 남겨 두고 인덱스로 찾을 범위만 더한다. */
	private static String firstPart(Condition condition) {
		List<Expression> arguments = condition.arguments(condition.columns().isPostgres() ? "SPLIT_PART" : "SUBSTRING_INDEX", 3);
		return !arguments.isEmpty() && condition.isEquality() && isSearchable(condition, arguments.getFirst()) && Condition.text(arguments.get(1)) != null
				&& Long.valueOf(1).equals(Condition.number(arguments.get(2))) && isSafe(condition.text())
						? "%s LIKE '%s%%' AND %s = %s".formatted(arguments.getFirst(), escaped(condition.text()), condition.left(), condition.right()) : null;
	}

	/** MySQL은 비교할 때 뒤의 빈칸을 무시하는 컬럼이 있어 뜻이 다르다. */
	private static String emptyLength(Condition condition) {
		List<Expression> arguments = Stream.of("LENGTH", "CHAR_LENGTH", "OCTET_LENGTH").map(name -> condition.arguments(name, 1)).filter(each -> !each.isEmpty()).findFirst().orElse(List.of());
		return !arguments.isEmpty() && condition.columns().isPostgres() && condition.isEquality() && Long.valueOf(0).equals(condition.number())
				&& "varchar".equals(condition.columns().type(arguments.getFirst())) ? arguments.getFirst() + " = ''" : null;
	}

	/** {@code HEX(token) = 'A1B2'} → {@code token = UNHEX('A1B2')} */
	private static String binaryAsText(Condition condition) {
		List<Expression> hex = condition.arguments("HEX", 1);
		if (!hex.isEmpty() && condition.isEquality() && isBinary(condition, hex.getFirst()) && condition.text() != null && condition.text().matches("([0-9A-F]{2})+")) {
			return "%s = UNHEX('%s')".formatted(hex.getFirst(), condition.text());
		}
		List<Expression> uuid = condition.arguments("BIN_TO_UUID", 1).isEmpty() ? condition.arguments("BIN_TO_UUID", 2) : condition.arguments("BIN_TO_UUID", 1);
		if (uuid.isEmpty() || !condition.isEquality() || !isBinary(condition, uuid.getFirst()) || condition.text() == null || !UUID.matcher(condition.text()).matches()) {
			return null;
		}
		return uuid.size() == 2 && Condition.number(uuid.get(1)) == null ? null
				: "%s = UUID_TO_BIN('%s'%s)".formatted(uuid.getFirst(), condition.text(), uuid.size() == 2 ? ", " + uuid.get(1) : "");
	}

	private static boolean isBinary(Condition condition, Expression column) {
		return Set.of("binary", "varbinary").contains(condition.columns().type(column));
	}

	private static String uuidAsText(Condition condition) {
		return condition.left() instanceof CastExpression cast && "uuid".equals(condition.columns().type(cast.getLeftExpression())) && condition.isEquality()
				&& cast.getColDataType() != null && cast.getColDataType().getDataType().matches("(?i)text|varchar|character varying")
				&& condition.text() != null && UUID.matcher(condition.text()).matches() ? cast.getLeftExpression() + " = '" + condition.text() + "'" : null;
	}

	/** {@code CONCAT(user_id, '-', code) = '7-AB'}. 앞이 숫자 컬럼이면 구분자에서 한 가지로만 나뉜다. */
	private static String numberAndText(Condition condition) {
		List<Expression> parts = condition.arguments("CONCAT", 3);
		// PostgreSQL의 a || ':' || b. MySQL의 ||는 잇기가 아닐 수 있다
		if (parts.isEmpty() && condition.columns().isPostgres() && condition.left() instanceof Concat outer && Condition.plain(outer.getLeftExpression()) instanceof Concat inner) {
			parts = List.of(Condition.plain(inner.getLeftExpression()), Condition.plain(inner.getRightExpression()), Condition.plain(outer.getRightExpression()));
		}
		if (parts.isEmpty() || !condition.isEquality() || !isSafe(condition.text()) || !condition.columns().isInteger(parts.get(0))) {
			return null;
		}
		String separator = Condition.text(parts.get(1));
		if (separator == null || !separator.matches("[-_:/|.#]")) {
			return null;
		}
		Matcher split = Pattern.compile("(-?\\d+)" + Pattern.quote(separator) + "(.+)").matcher(condition.text());
		if (!split.matches() || !NumberConditions.isWholeNumber(split.group(1))) {
			return null;
		}
		boolean integer = condition.columns().isInteger(parts.get(2));
		return integer ? !NumberConditions.isWholeNumber(split.group(2)) ? null : "%s = %s AND %s = %s".formatted(parts.get(0), split.group(1), parts.get(2), split.group(2))
				: isSearchable(condition, parts.get(2)) ? "%s = %s AND %s = '%s'".formatted(parts.get(0), split.group(1), parts.get(2), split.group(2)) : null;
	}

	/**
	 * {@code CONCAT(SUBSTR(c, 1, 3), '-', SUBSTR(c, 4)) = 'KR7-000000042'} → {@code c = 'KR7000000042'}. 자른 자리가 이어져 있고 값의
	 * 조각 길이가 자른 길이와 같으면 두 조건은 같다. c가 더 짧으면 이은 글자도 값보다 짧아 어느 쪽도 참이 아니다.
	 */
	private static String splitAndJoined(Condition condition) {
		String text = condition.text();
		if (!(condition.left() instanceof net.sf.jsqlparser.expression.Function joined) || !joined.getName().equalsIgnoreCase("CONCAT") || joined.getParameters() == null
				|| joined.getParameters().size() < 3 || joined.getParameters().size() % 2 == 0 || !condition.isEquality() || !isSafe(text)) {
			return null;
		}
		List<Expression> parts = condition.arguments("CONCAT", joined.getParameters().size());
		Column column = null;
		StringBuilder value = new StringBuilder();
		long next = 1;
		int at = 0;
		for (int i = 0; i < parts.size(); i += 2) {
			boolean last = i == parts.size() - 1;
			List<Expression> cut = i == 0 && !Condition.arguments(parts.get(i), "LEFT", 2).isEmpty() ? Condition.arguments(parts.get(i), "LEFT", 2) : null;
			Long length;
			Expression source;
			if (cut != null) {
				source = cut.get(0);
				length = Condition.number(cut.get(1));
			}
			else {
				List<Expression> substring = substring(parts.get(i), last ? 2 : 3);
				if (substring.isEmpty() || !Long.valueOf(next).equals(Condition.number(substring.get(1)))) {
					return null;
				}
				source = substring.get(0);
				length = last ? null : Condition.number(substring.get(2));
			}
			if (!(source instanceof Column found) || column != null && !found.toString().equals(column.toString()) || !last && (length == null || length < 1)) {
				return null;
			}
			column = found;
			if (last) {
				String rest = text.substring(at);
				return rest.isEmpty() || !condition.columns().isText(column) || !isSafe(value + rest) ? null : column + " = '" + value + rest + "'";
			}
			String separator = Condition.text(parts.get(i + 1));
			if (separator == null || separator.isEmpty() || at + length + separator.length() > text.length() || !text.startsWith(separator, at + length.intValue())) {
				return null;
			}
			value.append(text, at, at + length.intValue());
			at += length.intValue() + separator.length();
			next += length;
		}
		return null;
	}

	private static List<Expression> substring(Expression expression, int count) {
		return Stream.of("SUBSTRING", "SUBSTR", "MID").map(name -> Condition.arguments(expression, name, count)).filter(each -> !each.isEmpty()).findFirst().orElse(List.of());
	}

	/** char는 뒤의 빈칸을 붙이고 떼는 방식이 DB마다 달라 뺀다. */
	static boolean isSearchable(Condition condition, Expression column) {
		return isSearchable(condition.columns(), column);
	}

	static boolean isSearchable(Condition.Columns columns, Expression column) {
		return columns.isText(column) && !(columns.isPostgres() && "char".equals(columns.type(column)));
	}

	/** 그대로 따옴표 안에 넣어도 되고, 뒤의 빈칸 때문에 비교 결과가 달라지지 않는 글자 */
	static boolean isSafe(String text) {
		return text != null && !text.isEmpty() && text.equals(text.strip()) && !text.matches("(?s).*['\\\\\\p{Cntrl}].*");
	}

	static String escaped(String text) {
		return text.replace("%", "\\%").replace("_", "\\_");
	}

	/** 숫자와 기호뿐이라 대소문자 구별이 없는 글자 */
	static boolean hasNoLetters(String text) {
		return text.toLowerCase(Locale.ROOT).equals(text.toUpperCase(Locale.ROOT));
	}

}
