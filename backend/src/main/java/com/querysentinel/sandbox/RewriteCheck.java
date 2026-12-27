package com.querysentinel.sandbox;

import com.querysentinel.common.Engine;
import com.querysentinel.query.SelectParser;
import com.querysentinel.query.SqlText;
import java.sql.Connection;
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
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Column;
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

	private static final int MAX_LITERALS = 12;

	private static final Pattern STRING = Pattern.compile("'((?:[^'\\\\]|''|\\\\.)*)'");

	private static final Pattern NUMBER = Pattern.compile("(?<![\\w.])\\d{1,18}(?:\\.\\d{1,10})?(?![\\w.])");

	/** 순위가 같은 행이 있으면 어느 행이 나올지 정해지지 않는 구문 */
	private static final Pattern PICKS_ROWS = Pattern.compile("\\b(?:LIMIT|OVER|RAND|RANDOM|FETCH|DISTINCT\\s+ON)\\b", Pattern.CASE_INSENSITIVE);

	private static final Pattern LIMIT = Pattern.compile("\\bLIMIT\\s+(\\d{1,18})(?:\\s*,\\s*(\\d{1,18})|\\s+OFFSET\\s+(\\d{1,18}))?", Pattern.CASE_INSENSITIVE);

	private static final Pattern FETCH = Pattern.compile("\\bFETCH\\b", Pattern.CASE_INSENSITIVE);

	private static final Pattern GROUPS = Pattern.compile("\\b(?:GROUP\\s+BY|DISTINCT)\\b", Pattern.CASE_INSENSITIVE);

	private static final Pattern INDEX_HINT = Pattern.compile("\\b(?:FORCE|USE|IGNORE)\\s+(?:INDEX|KEY)\\b", Pattern.CASE_INSENSITIVE);

	private static final Pattern SEPARATOR = Pattern.compile("[-_:/|.#].*");

	private static final Pattern PREFIX = Pattern.compile("[A-Za-z0-9]+");

	private RewriteCheck() {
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
		// MySQL은 대소문자만 다른 값을 한 그룹으로 묶고 먼저 읽은 글자를 보여 준다. 두 쿼리가 다른 인덱스로 읽으면 뜻이 같아도 글자가 갈린다.
		// 그래서 묶는 쿼리는 비교 테이블의 보조 인덱스를 지워 같은 순서로 읽게 한다. 힌트가 인덱스를 부르면 지우지 않는다
		boolean sameReadOrder = !postgres && !picksRows && GROUPS.matcher(SqlText.maskLiterals(original)).find()
				&& !INDEX_HINT.matcher(SqlText.maskLiterals(original + " " + rewritten)).find();
		// MariaDB에는 이 설정이 없다
		boolean mysql = !postgres && !connection.getMetaData().getDatabaseProductVersion().contains("MariaDB");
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
			if (mysql) {
				// MySQL 8.4는 행마다 범위를 다시 정하는 계획(Range checked for each record)에서 행을 빠뜨릴 때가 있어,
				// 원래 쿼리의 틀린 답과 비교하게 된다. 뜻은 실행 계획과 무관하므로 두 쿼리 모두 범위 탐색 없이 읽는다
				statement.execute("SET SESSION range_optimizer_max_mem_size = 1");
			}
			for (int round = 0; round < ROUNDS + FEW_ROWS.length; round++) {
				int at = 0;
				int rows = round < ROUNDS ? ROWS : FEW_ROWS[round - ROUNDS];
				for (String table : tables) {
					if (postgres) {
						PostgresEdgeRows.fill(connection, statement, table, sources.get(at++), rows, table + round, numbers, strings);
					}
					else {
						MysqlEdgeRows.fill(connection, statement, schema, table, sources.get(at++), rows, table + round, numbers, strings);
						if (sameReadOrder) {
							MysqlEdgeRows.dropPlainIndexes(statement, table);
						}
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
		finally {
			if (mysql) {
				// 이 연결은 다음 제안의 측정에도 쓰여 설정을 되돌린다
				try (Statement reset = connection.createStatement()) {
					reset.execute("SET SESSION range_optimizer_max_mem_size = DEFAULT");
				}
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
		List<Expression> originals = conditions(before);
		Set<String> kept = originals.stream().map(each -> plain(each.toString())).collect(Collectors.toSet());
		Set<String> now = conditions(after).stream().map(each -> plain(each.toString())).collect(Collectors.toSet());
		Set<String> implied = originals.stream().map(RewriteCheck::impliedPrefix).filter(Objects::nonNull).map(RewriteCheck::plain)
			.collect(Collectors.toSet());
		String text = plain(original.toString());
		return now.containsAll(kept) && now.stream().filter(condition -> !kept.contains(condition) && !implied.contains(condition))
			.anyMatch(condition -> !literals(STRING, text).containsAll(literals(STRING, condition))
					|| !literals(NUMBER, SqlText.maskLiterals(text)).containsAll(literals(NUMBER, SqlText.maskLiterals(condition))));
	}

	/** WHERE, ON, HAVING에 AND로 묶인 조건들. HAVING을 WHERE로 옮긴 것은 바꾼 조건이지 더한 조건이 아니다. */
	private static List<Expression> conditions(PlainSelect select) {
		List<Expression> found = new ArrayList<>();
		collect(select.getWhere(), found);
		collect(select.getHaving(), found);
		if (select.getJoins() != null) {
			select.getJoins().forEach(join -> join.getOnExpressions().forEach(on -> collect(on, found)));
		}
		return found;
	}

	private static void collect(Expression expression, List<Expression> found) {
		if (expression instanceof AndExpression and) {
			collect(and.getLeftExpression(), found);
			collect(and.getRightExpression(), found);
		}
		else if (expression instanceof ParenthesedExpressionList<?> group && group.size() == 1) {
			collect(group.get(0), found);
		}
		else if (expression != null) {
			found.add(expression);
		}
	}

	/**
	 * {@code CONCAT(code, '-', …) LIKE 'K01-%'}이면 반드시 참인 {@code code LIKE 'K01%'}. code가 K01보다 짧으면 그 자리에 구분자가 오는데
	 * 구분자는 글자나 숫자가 아니라 일치할 수 없다. 이렇게 증명되는 조건은 지어낸 것이 아니다.
	 */
	private static String impliedPrefix(Expression condition) {
		if (!(condition instanceof LikeExpression like) || like.isNot() || like.getEscape() != null
				|| like.getLikeKeyWord() != LikeExpression.KeyWord.LIKE || !(like.getLeftExpression() instanceof Function joined)
				|| !joined.getName().equalsIgnoreCase("CONCAT") || joined.getParameters() == null || joined.getParameters().size() < 2
				|| !(joined.getParameters().get(0) instanceof Column column)
				|| !(joined.getParameters().get(1) instanceof StringValue separator) || !SEPARATOR.matcher(separator.getValue()).matches()
				|| !(like.getRightExpression() instanceof StringValue pattern)
				|| !joined.getParameters().stream().allMatch(each -> each instanceof Column
						|| each instanceof StringValue literal && literal.getPrefix() == null)) {
			return null;
		}
		var start = PREFIX.matcher(pattern.getValue());
		return start.lookingAt() ? column + " LIKE '" + start.group() + "%'" : null;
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

	static boolean isDate(String text) {
		try {
			LocalDate.parse(text.length() > 10 ? text.substring(0, 10) : text);
			return true;
		}
		catch (DateTimeParseException e) {
			return false;
		}
	}

}
