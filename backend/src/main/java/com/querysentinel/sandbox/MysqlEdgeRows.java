package com.querysentinel.sandbox;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;



/** 재작성 검사에 쓰는 MySQL의 경계값 행을 채운다. 쿼리의 상수 주변 값을 골라 결과가 갈리는 행을 만든다. */
final class MysqlEdgeRows {

	private static final Set<String> INTEGERS = Set.of("tinyint", "smallint", "mediumint", "int", "bigint");
	private static final Set<String> DECIMALS = Set.of("decimal", "float", "double");
	private static final Set<String> TEXTS = Set.of("char", "varchar", "tinytext", "text", "mediumtext", "longtext");
	private static final Set<String> TIMES = Set.of("date", "datetime", "timestamp");
	private record ColumnInfo(String name, String type, boolean nullable, boolean primary) {
	}
	/** 테이블끼리 짝이 맞는 행이 생기도록 정수 컬럼에 넣는 작은 값의 개수 */
	private static final int KEYS = 20;
	private static final int SPREAD_DAYS = 1000;

	private MysqlEdgeRows() {
	}

	static void fill(Connection connection, Statement statement, String schema, String table, String source, int rows, String salt,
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

	/** 유니크가 아닌 인덱스를 지운다. 지울 수 없는 인덱스(AUTO_INCREMENT 컬럼의 유일한 키)는 둔다. */
	static void dropPlainIndexes(Statement statement, String table) throws SQLException {
		String name = SandboxSchema.quote(table);
		Set<String> indexes = new LinkedHashSet<>();
		try (ResultSet rs = statement.executeQuery("SHOW INDEX FROM " + name)) {
			while (rs.next()) {
				if (rs.getInt("Non_unique") == 1) {
					indexes.add(rs.getString("Key_name"));
				}
			}
		}
		for (String index : indexes) {
			try {
				statement.execute("ALTER TABLE " + name + " DROP INDEX " + SandboxSchema.quote(index));
			}
			catch (SQLException e) {
				// 남겨 두면 검사가 더 엄격해질 뿐이다
			}
		}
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

	private static List<ColumnInfo> columns(Connection connection, String schema, String table) throws SQLException {
		List<ColumnInfo> columns = new ArrayList<>();
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT COLUMN_NAME, DATA_TYPE, IS_NULLABLE, COLUMN_KEY FROM information_schema.COLUMNS "
						+ "WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? AND COALESCE(GENERATION_EXPRESSION, '') = '' ORDER BY ORDINAL_POSITION")) {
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
