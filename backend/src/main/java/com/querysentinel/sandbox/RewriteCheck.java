package com.querysentinel.sandbox;

import com.querysentinel.common.Engine;
import com.querysentinel.query.SelectParser;
import com.querysentinel.query.SqlText;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SetOperationList;

/**
 * 재작성한 쿼리의 뜻이 원래와 같은지, 두 쿼리에 나온 값과 그 경계값, NULL로 채운 작은 테이블에서 비교한다.
 * 지금 데이터에서 우연히 결과가 같은 재작성을 걸러낸다. 같다는 증명은 아니다.
 */
public final class RewriteCheck {

	/** UNKNOWN은 행이 하나도 나오지 않았거나, 순위가 같은 행 때문에 결과가 정해지지 않아 행 수까지만 비교한 것이다. */
	public enum Result {

		SAME, DIFFERENT, UNKNOWN

	}

	private static final int ROUNDS = 8;

	private static final int ROWS = 200;

	/** 마지막 두 번은 행이 이만큼뿐이다. n번째 행을 기준으로 바꾼 재작성은 행이 n개보다 적으면 결과가 달라진다. */
	private static final int[] FEW_ROWS = { 5, 1 };

	/** 테이블끼리 짝이 맞는 행이 생기도록 정수 컬럼에 넣는 작은 값의 개수 */
	private static final int KEYS = 20;

	private static final int SPREAD_DAYS = 1000;

	private static final int MAX_LITERALS = 12;

	private static final Pattern STRING = Pattern.compile("'((?:[^'\\\\]|''|\\\\.)*)'");

	private static final Pattern NUMBER = Pattern.compile("(?<![\\w.])\\d{1,18}(?:\\.\\d{1,10})?(?![\\w.])");

	/** 순위가 같은 행이 있으면 어느 행이 나올지 정해지지 않는 구문 */
	private static final Pattern PICKS_ROWS = Pattern.compile("\\b(?:LIMIT|OVER|RAND|RANDOM|FETCH|DISTINCT\\s+ON)\\b", Pattern.CASE_INSENSITIVE);

	private static final Pattern LIMIT = Pattern.compile("\\bLIMIT\\s+(\\d{1,18})(?:\\s*,\\s*(\\d{1,18})|\\s+OFFSET\\s+(\\d{1,18}))?", Pattern.CASE_INSENSITIVE);

	private static final Pattern FETCH = Pattern.compile("\\bFETCH\\b", Pattern.CASE_INSENSITIVE);

	private static final Set<String> INTEGERS = Set.of("tinyint", "smallint", "mediumint", "int", "bigint");

	private static final Set<String> DECIMALS = Set.of("decimal", "float", "double");

	private static final Set<String> TEXTS = Set.of("char", "varchar", "tinytext", "text", "mediumtext", "longtext");

	private static final Set<String> TIMES = Set.of("date", "datetime", "timestamp");

	private RewriteCheck() {
	}

	private record ColumnInfo(String name, String type, boolean nullable, boolean primary) {
	}

	/**
	 * 테이블들의 내용을 바꾸므로 버릴 임시 스키마에서만 부른다.
	 * @param connection 임시 스키마를 고른 연결
	 */
	public static Result compare(Connection connection, String schema, Collection<String> tables, String original,
			String rewritten, int timeoutSeconds) throws SQLException {
		if (addsLimit(original, rewritten) || addsCondition(SelectParser.parse(original).select(), SelectParser.parse(rewritten).select())) {
			return Result.DIFFERENT;
		}
		boolean fixedRows = !picksRows(original);
		boolean picksRows = picksRows(withoutLimit(original)) || picksRows(withoutLimit(rewritten));
		String before = picksRows ? original : withoutLimit(original);
		String after = picksRows ? rewritten : withoutLimit(rewritten);
		boolean undecided = false;
		List<String> numbers = literals(NUMBER, SqlText.maskLiterals(before), SqlText.maskLiterals(after));
		List<String> strings = literals(STRING, before, after);
		List<String> sources = new ArrayList<>();
		boolean seen = false;
		boolean postgres = Engine.of(connection) == Engine.POSTGRES;
		try (Statement statement = connection.createStatement()) {
			for (String table : tables) {
				String source = "qs_source_" + sources.size();
				if (postgres) {
					PostgresEdgeRows.rename(statement, table, source);
				}
				else {
					statement.execute("RENAME TABLE " + SandboxSchema.quote(table) + " TO " + source);
				}
				sources.add(source);
			}
			for (int round = 0; round < ROUNDS + FEW_ROWS.length; round++) {
				int at = 0;
				int rows = round < ROUNDS ? ROWS : FEW_ROWS[round - ROUNDS];
				for (String table : tables) {
					if (postgres) {
						PostgresEdgeRows.fill(connection, statement, table, sources.get(at++), rows, table + round, numbers, strings);
					}
					else {
						fill(connection, statement, schema, table, sources.get(at++), rows, table + round, numbers, strings);
					}
				}
				ResultFingerprint expected;
				ResultFingerprint actual;
				try {
					// 원래 쿼리가 부르는 함수가 쓰기를 할 수 있어 비교하는 동안은 읽기 전용이다
					connection.setReadOnly(true);
					expected = ResultFingerprint.of(connection, before, timeoutSeconds);
					actual = ResultFingerprint.of(connection, after, timeoutSeconds);
				}
				catch (SQLException e) {
					return Result.UNKNOWN;
				}
				finally {
					makeWritable(connection);
				}
				// 순위가 같은 행 중 어느 것이 나올지는 정해지지 않아도 몇 행이 나오는지는 정해진다
				if (picksRows && !fixedRows ? expected.rows() != actual.rows() : !expected.hasSameRows(actual)) {
					return Result.DIFFERENT;
				}
				undecided |= !expected.hasSameRows(actual);
				seen |= expected.rows() > 0;
			}
		}
		return seen && !undecided ? Result.SAME : Result.UNKNOWN;
	}

	private static void makeWritable(Connection connection) throws SQLException {
		// PostgreSQL은 결과를 나눠 읽느라 연 트랜잭션 안에서는 읽기 전용을 풀 수 없다
		if (!connection.getAutoCommit()) {
			connection.rollback();
			connection.setAutoCommit(true);
		}
		connection.setReadOnly(false);
	}

	/** 원래 없던 LIMIT으로 일부만 읽는지. 작은 비교 데이터로는 큰 LIMIT의 차이가 드러나지 않는다. 최신 한 행을 찾는 LIMIT 1은 비교로 가린다. */
	private static boolean addsLimit(String original, String rewritten) {
		if (FETCH.matcher(SqlText.maskLiterals(rewritten)).find() && !FETCH.matcher(SqlText.maskLiterals(original)).find()) {
			return true;
		}
		// ROW_NUMBER() <= 10을 LIMIT 10으로 바꾸는 것처럼, 원래 조건에 있던 수는 쓸 수 있다
		Set<Long> allowed = NUMBER.matcher(SqlText.maskLiterals(original)).results().map(MatchResult::group).filter(number -> !number.contains("."))
			.map(Long::parseLong).collect(Collectors.toSet());
		allowed.add(1L);
		LIMIT.matcher(SqlText.maskLiterals(original)).results().forEach(match -> {
			// 건너뛸 행까지 안쪽에서 읽을 수 있다
			allowed.add(Long.parseLong(match.group(1)) + Stream.of(match.group(2), match.group(3)).filter(Objects::nonNull).mapToLong(Long::parseLong).sum());
		});
		return LIMIT.matcher(SqlText.maskLiterals(rewritten)).results()
			.anyMatch(match -> !allowed.contains(Long.parseLong(match.group(match.group(2) == null ? 1 : 2))));
	}

	/** 원래 조건을 모두 그대로 두고, 원래 없던 값으로 조건을 더했는지. 지금 데이터에서만 맞는 범위(id BETWEEN 1 AND 200000)를 지어낸 것이다. */
	private static boolean addsCondition(Select original, Select rewritten) {
		if (original instanceof SetOperationList before && rewritten instanceof SetOperationList after) {
			return before.getSelects().size() == after.getSelects().size() && IntStream.range(0, before.getSelects().size())
				.anyMatch(i -> addsCondition(before.getSelects().get(i), after.getSelects().get(i)));
		}
		if (original instanceof ParenthesedSelect before) {
			return addsCondition(before.getSelect(), rewritten);
		}
		if (rewritten instanceof ParenthesedSelect after) {
			return addsCondition(original, after.getSelect());
		}
		if (!(original instanceof PlainSelect before) || !(rewritten instanceof PlainSelect after)) {
			return false;
		}
		Set<String> kept = conditions(before);
		Set<String> now = conditions(after);
		String text = plain(original.toString());
		return now.containsAll(kept) && now.stream().filter(condition -> !kept.contains(condition))
			.anyMatch(condition -> !literals(STRING, text).containsAll(literals(STRING, condition))
					|| !literals(NUMBER, SqlText.maskLiterals(text)).containsAll(literals(NUMBER, SqlText.maskLiterals(condition))));
	}

	/** WHERE와 ON에 AND로 묶인 조건들. 테이블 별칭과 대소문자는 가리지 않는다. */
	private static Set<String> conditions(PlainSelect select) {
		Set<String> found = new LinkedHashSet<>();
		collect(select.getWhere(), found);
		if (select.getJoins() != null) {
			select.getJoins().forEach(join -> join.getOnExpressions().forEach(on -> collect(on, found)));
		}
		return found;
	}

	private static void collect(Expression expression, Set<String> found) {
		if (expression instanceof AndExpression and) {
			collect(and.getLeftExpression(), found);
			collect(and.getRightExpression(), found);
		}
		else if (expression instanceof ParenthesedExpressionList<?> group && group.size() == 1) {
			collect(group.get(0), found);
		}
		else if (expression != null) {
			found.add(plain(expression.toString()));
		}
	}

	/** 문자열 안의 글자도 바뀌므로 같은 방법으로 바꾼 것끼리만 비교한다. */
	private static String plain(String sql) {
		return sql.toLowerCase(Locale.ROOT).replaceAll("`|\\b[a-z_]\\w*\\.", "");
	}

	private static boolean picksRows(String sql) {
		return PICKS_ROWS.matcher(SqlText.maskLiterals(sql)).find();
	}

	/** 원래 쿼리의 정렬을 빠뜨리거나 바꿨는지. 별칭과 대소문자만 다르면 같은 정렬로 본다. */
	public static boolean changesOrder(String original, String rewritten) {
		return !orderBy(original).equals(orderBy(rewritten));
	}

	private static String orderBy(String sql) {
		var elements = SelectParser.parse(sql).select().getOrderByElements();
		return elements == null ? ""
				: elements.stream().map(element -> element.toString().toLowerCase(Locale.ROOT).replaceAll("`|\\w+\\.|\\s+asc$", ""))
					.collect(Collectors.joining(","));
	}

	/** 맨 바깥의 LIMIT은 순위가 같은 행 때문에 결과가 달라질 수 있어 떼고 비교한다. */
	private static String withoutLimit(String sql) {
		Select select = SelectParser.parse(sql).select();
		select.setLimit(null);
		select.setOffset(null);
		select.setFetch(null);
		return select.toString();
	}

	private static List<String> literals(Pattern pattern, String... queries) {
		Set<String> found = new LinkedHashSet<>();
		for (String query : queries) {
			pattern.matcher(query).results().map(match -> match.groupCount() == 0 ? match.group() : match.group(1)).forEach(found::add);
		}
		return found.stream().limit(MAX_LITERALS).toList();
	}

	private static void fill(Connection connection, Statement statement, String schema, String table, String source, int rows, String salt,
			List<String> numbers, List<String> strings) throws SQLException {
		String name = SandboxSchema.quote(table);
		statement.execute("DROP TABLE IF EXISTS " + name);
		statement.execute("CREATE TABLE " + name + " LIKE " + source);
		List<ColumnInfo> columns = columns(connection, schema, source);
		// 유니크 값이 겹치는 행은 넣지 않는다
		statement.execute("INSERT IGNORE INTO " + name + " ("
				+ columns.stream().map(column -> SandboxSchema.quote(column.name())).collect(Collectors.joining(", ")) + ") SELECT "
				+ columns.stream().map(column -> value(column, salt, numbers, strings)).collect(Collectors.joining(", "))
				+ " FROM (SELECT s.*, ROW_NUMBER() OVER () AS qs_n FROM " + source + " s LIMIT " + rows + ") q");
	}

	private static String value(ColumnInfo column, String salt, List<String> numbers, List<String> strings) {
		String original = SandboxSchema.quote(column.name());
		List<String> choices = new ArrayList<>();
		if (INTEGERS.contains(column.type())) {
			numbers.stream().filter(number -> !number.contains(".")).forEach(number -> choices.addAll(List.of(number, number + " - 1", number + " + 1")));
			if (column.primary()) {
				return choices.isEmpty() ? "qs_n" : "COALESCE(ELT(qs_n, " + String.join(", ", choices) + "), qs_n)";
			}
			String key = "1 + " + random(column, salt + "key", KEYS);
			int keys = Math.max(choices.size(), 2);
			IntStream.range(0, keys).forEach(i -> choices.add(key));
		}
		else if (DECIMALS.contains(column.type())) {
			numbers.forEach(number -> choices.addAll(List.of(number, number + " - 0.01", number + " + 0.01")));
		}
		else if (TEXTS.contains(column.type())) {
			// 역슬래시가 있으면 앞뒤를 자른 뒤에 따옴표가 깨질 수 있다
			// 원래 숫자로 적은 값에 따옴표만 붙인 재작성은 규칙도 권한다. '12x'를 12로 읽는 차이까지 따지지 않는다
			for (String text : strings.stream().filter(text -> !text.contains("\\") && !numbers.contains(text)).toList()) {
				String plain = text.replaceAll("^%+|%+$", "");
				// 대소문자만 다른 값은 해시처럼 글자를 그대로 비교하던 조건을 =로 바꾼 재작성을 찾는다
				choices.addAll(List.of("'" + plain + "'", "UPPER('" + plain + "')", "LOWER('" + plain + "')", "CONCAT('" + plain + "', 'x')", "CONCAT('x', '" + plain + "')"));
			}
			numbers.forEach(number -> choices.add("'" + number + "'"));
			choices.add("CAST(1 + " + random(column, salt + "key", KEYS) + " AS CHAR)");
			choices.add("CAST(1 + " + random(column, salt + "key", KEYS) + " AS CHAR)");
		}
		else if (TIMES.contains(column.type())) {
			// 0.5초는 DATETIME(3) 같은 컬럼에서 23:59:59까지로 끊은 재작성을 찾는다
			for (String text : strings.stream().filter(RewriteCheck::isDate).toList()) {
				String time = "CAST('" + text + "' AS DATETIME)";
				choices.addAll(List.of(time, time + " - INTERVAL 1 SECOND", time + " + INTERVAL 1 SECOND", time + " - INTERVAL 1 DAY",
						time + " + INTERVAL 1 DAY", time + " + INTERVAL 10 HOUR", time + " + INTERVAL 0.5 SECOND", time + " + INTERVAL 1 MONTH"));
			}
			// 앞의 200행은 날짜가 몰려 있기 쉬워, 최근 며칠만 읽도록 바꾼 재작성을 놓친다
			choices.add(original + " - INTERVAL " + random(column, salt + "days", SPREAD_DAYS) + " DAY");
			numbers.stream().filter(number -> number.matches("1\\d{9}")).forEach(number -> choices
				.addAll(List.of("FROM_UNIXTIME(" + number + ")", "FROM_UNIXTIME(" + number + " - 1)", "FROM_UNIXTIME(" + number + " + 1)")));
		}
		choices.add(original);
		if (column.nullable()) {
			choices.add("NULL");
		}
		return "ELT(1 + " + random(column, salt, choices.size()) + ", " + String.join(", ", choices) + ")";
	}

	/** 행과 컬럼마다 정해진 0 이상 bound 미만의 값. 난수를 쓰지 않아 다시 돌려도 결과가 같다. */
	private static String random(ColumnInfo column, String salt, int bound) {
		return "(CONV(LEFT(MD5(CONCAT('" + (salt + column.name()).replaceAll("\\W", "") + "', qs_n)), 8), 16, 10) MOD " + bound + ")";
	}

	static boolean isDate(String text) {
		try {
			LocalDate.parse(text.length() > 10 ? text.substring(0, 10) : text);
			return true;
		}
		catch (DateTimeParseException e) {
			return false;
		}
	}

	private static List<ColumnInfo> columns(Connection connection, String schema, String table) throws SQLException {
		List<ColumnInfo> columns = new ArrayList<>();
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT COLUMN_NAME, DATA_TYPE, IS_NULLABLE, COLUMN_KEY FROM information_schema.COLUMNS "
						+ "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND GENERATION_EXPRESSION = '' ORDER BY ORDINAL_POSITION")) {
			statement.setString(1, schema);
			statement.setString(2, table);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					columns.add(new ColumnInfo(rs.getString(1), rs.getString(2).toLowerCase(Locale.ROOT), "YES".equals(rs.getString(3)),
							"PRI".equals(rs.getString(4))));
				}
			}
		}
		return columns;
	}

}
