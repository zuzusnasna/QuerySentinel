package com.querysentinel.sandbox;

import com.querysentinel.measure.PostgresSchema;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** RewriteCheck가 PostgreSQL에서 쓰는 비교용 행. 쿼리에 나온 값과 그 경계값, NULL, 원래 값을 섞는다. */
final class PostgresEdgeRows {

	private static final Map<String, String> INTEGER_MAX = Map.of("smallint", "32767", "int", "2147483647", "bigint", "9223372036854775807");

	private static final Pattern DECIMAL = Pattern.compile("numeric\\((\\d+),(\\d+)\\)");

	private static final Pattern UUID = Pattern.compile("(?i)[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");

	/** 날짜로 시작해도 주문 번호('2026-06-01-001')처럼 시각이 아닌 문자열은 형변환이 오류다. */
	private static final Pattern TIMESTAMP = Pattern.compile(
			"\\d{4}-\\d\\d-\\d\\d([ T]([01]\\d|2[0-3]):[0-5]\\d(:[0-5]\\d(\\.\\d+)?)?(Z|[+-](0\\d|1[0-4])(:?[0-5]\\d)?)?)?");

	/** 0부터 {@code KEYS - 1}까지 고른다. 테이블끼리 짝이 맞는 행이 생기게 한다. */
	private static final int KEYS = 20;

	private static final int SPREAD_DAYS = 1000;

	/** @param type 길이까지 적은 실제 타입, kind는 규칙이 아는 이름 */
	private record ColumnInfo(String name, String type, String kind, boolean nullable, boolean primary, boolean labels) {
	}

	private PostgresEdgeRows() {
	}

	static void rename(Statement statement, String table, String source) throws SQLException {
		statement.execute("ALTER TABLE " + PostgresSandbox.quote(table) + " RENAME TO " + source);
	}

	static void fill(Connection connection, Statement statement, String table, String source, int rows, String salt,
			List<String> numbers, List<String> strings) throws SQLException {
		String name = PostgresSandbox.quote(table);
		statement.execute("DROP TABLE IF EXISTS " + name);
		// shortcut: CHECK에 걸리면 한 행이 아니라 문장 전체가 실패해 가져오지 않는다. CHECK가 있어야만 같은 재작성은 권하지 않게 된다
		statement.execute("CREATE TABLE " + name + " (LIKE " + source + " INCLUDING INDEXES INCLUDING GENERATED)");
		List<ColumnInfo> columns = columns(connection, source);
		// 유니크 값이 겹치는 행은 넣지 않는다
		statement.execute("INSERT INTO " + name + " ("
				+ columns.stream().map(column -> PostgresSandbox.quote(column.name())).collect(Collectors.joining(", ")) + ") SELECT "
				+ columns.stream().map(column -> value(column, salt, numbers, strings)).collect(Collectors.joining(", "))
				+ " FROM (SELECT s.*, ROW_NUMBER() OVER () AS qs_n FROM " + source + " s LIMIT " + rows + ") q ON CONFLICT DO NOTHING");
	}

	private static String value(ColumnInfo column, String salt, List<String> numbers, List<String> strings) {
		String original = PostgresSandbox.quote(column.name());
		String key = "(1 + " + random(column, salt + "key", KEYS) + ")";
		List<String> choices = new ArrayList<>();
		if (INTEGER_MAX.containsKey(column.kind())) {
			List<String> values = numbers.stream().filter(number -> !number.contains(".")).flatMap(number -> List.of(number, number + " - 1", number + " + 1").stream())
				.map(value -> limited(value, INTEGER_MAX.get(column.kind()), column.type())).toList();
			if (column.primary()) {
				return numbered(values, "qs_n", column.type());
			}
			choices.addAll(values);
			IntStream.range(0, Math.max(values.size(), 2)).forEach(i -> choices.add(key));
		}
		else if (Set.of("decimal", "real", "double").contains(column.kind())) {
			Matcher size = DECIMAL.matcher(column.type());
			String max = size.matches() ? "9".repeat(Math.max(1, Integer.parseInt(size.group(1)) - Integer.parseInt(size.group(2)))) : "9e30";
			numbers.forEach(number -> List.of(number, number + " - 0.01", number + " + 0.01").forEach(value -> choices.add(limited(value, max, column.type()))));
		}
		else if (Set.of("varchar", "char").contains(column.kind())) {
			// 역슬래시가 있으면 앞뒤를 자른 뒤에 따옴표가 깨질 수 있다
			for (String text : strings.stream().filter(text -> !text.contains("\\")).toList()) {
				String plain = "'" + text.replaceAll("^%+|%+$", "") + "'";
				choices.addAll(List.of(plain, "upper(" + plain + ")", "lower(" + plain + ")", plain + " || 'x'", "'x' || " + plain));
			}
			numbers.forEach(number -> choices.add("'" + number + "'"));
			choices.add(key);
			choices.add(key);
		}
		else if (Set.of("date", "timestamp").contains(column.kind())) {
			// 0.5초는 23:59:59까지로 끊은 재작성을 찾는다
			for (String text : strings.stream().filter(RewriteCheck::isDate).toList()) {
				String time = "CAST('" + (TIMESTAMP.matcher(text).matches() ? text : text.substring(0, 10)) + "' AS timestamp)";
				choices.add(time);
				List.of("- INTERVAL '1 second'", "+ INTERVAL '1 second'", "- INTERVAL '1 day'", "+ INTERVAL '1 day'", "+ INTERVAL '10 hours'",
						"+ INTERVAL '0.5 seconds'", "+ INTERVAL '1 month'").forEach(shift -> choices.add(time + " " + shift));
			}
			// 현재 시각과 비교하는 조건은 문자열이 없어, 지금 주변의 값을 넣는다
			for (int days : new int[] { 0, 1, 7, 30, 90, 365 }) {
				choices.add("CURRENT_DATE - INTERVAL '" + days + " days' + INTERVAL '1 hour' * " + random(column, salt + "hours", 48));
			}
			choices.add(original + " - INTERVAL '1 day' * " + random(column, salt + "days", SPREAD_DAYS));
			numbers.stream().filter(number -> number.matches("1\\d{9}"))
				.forEach(number -> choices.addAll(List.of("to_timestamp(" + number + ")", "to_timestamp(" + number + " - 1)", "to_timestamp(" + number + " + 1)")));
		}
		else if (column.kind().equals("tinyint")) {
			choices.addAll(List.of("true", "false"));
		}
		else if (column.kind().equals("uuid")) {
			List<String> values = strings.stream().filter(text -> UUID.matcher(text).matches()).map(text -> "'" + text + "'").toList();
			if (column.primary()) {
				return numbered(values, "md5(qs_n::text)", column.type());
			}
			choices.addAll(values);
			IntStream.range(0, Math.max(values.size(), 2)).forEach(i -> choices.add("md5(" + key + "::text)"));
		}
		else if (column.labels()) {
			choices.add("(enum_range(NULL::" + column.type() + "))[1 + " + random(column, salt + "label", 1000) + " % cardinality(enum_range(NULL::" + column.type() + "))]");
		}
		choices.add(original);
		if (column.nullable()) {
			choices.add("NULL");
		}
		return pick(random(column, salt, choices.size()), choices, 0, column.type(), null);
	}

	/** 앞의 행부터 values를 하나씩 넣고, 나머지는 행 번호로 만든 값을 넣는다. */
	private static String numbered(List<String> values, String rest, String type) {
		return values.isEmpty() ? cast(rest, type) : pick("qs_n", values, 1, type, rest);
	}

	private static String pick(String at, List<String> choices, int first, String type, String rest) {
		return "CASE " + at + IntStream.range(0, choices.size()).mapToObj(i -> " WHEN " + (first + i) + " THEN " + cast(choices.get(i), type))
			.collect(Collectors.joining()) + (rest == null ? "" : " ELSE " + cast(rest, type)) + " END";
	}

	/** 직접 형변환하면 긴 문자열은 오류 없이 잘린다. */
	private static String cast(String value, String type) {
		return "CAST(" + value + " AS " + type + ")";
	}

	/** 숫자는 범위를 넘으면 오류라 가장 큰 값으로 줄인다. */
	private static String limited(String value, String max, String type) {
		return type.equals("real") || type.equals("double precision") ? value : "least(" + value + "::numeric, " + max + ")";
	}

	/** 행과 컬럼마다 정해진 0 이상 bound 미만의 값. 난수를 쓰지 않아 다시 돌려도 결과가 같다. */
	private static String random(ColumnInfo column, String salt, int bound) {
		return "(('x' || substr(md5('" + (salt + column.name()).replaceAll("\\W", "") + "' || qs_n), 1, 8))::bit(32)::bigint % " + bound + ")";
	}

	private static List<ColumnInfo> columns(Connection connection, String table) throws SQLException {
		Map<String, ColumnInfo> columns = new LinkedHashMap<>();
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT a.attname, format_type(a.atttypid, a.atttypmod), format_type(a.atttypid, NULL), NOT a.attnotnull, "
						+ "EXISTS (SELECT 1 FROM pg_index i WHERE i.indrelid = a.attrelid AND i.indisprimary AND a.attnum = ANY (i.indkey)), t.typtype = 'e' "
						+ "FROM pg_attribute a JOIN pg_type t ON t.oid = a.atttypid "
						+ "WHERE a.attrelid = ?::regclass AND a.attnum > 0 AND NOT a.attisdropped AND a.attgenerated = '' ORDER BY a.attnum")) {
			statement.setString(1, table);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					columns.put(rs.getString(1), new ColumnInfo(rs.getString(1), rs.getString(2), PostgresSchema.type(rs.getString(3)),
							rs.getBoolean(4), rs.getBoolean(5), rs.getBoolean(6)));
				}
			}
		}
		return List.copyOf(columns.values());
	}

}
