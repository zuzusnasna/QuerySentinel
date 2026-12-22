package com.querysentinel.diagnose;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** MySQL이 스스로 모아 둔 쿼리 통계를 읽는다. 값은 DB가 이미 {@code ?}로 바꿔 두어 실제 데이터를 보지 않는다. */
final class DigestReader {

	private static final int LIMIT = 200;

	/** SELECT 권한이 없을 때의 MySQL 오류 번호 */
	private static final int DENIED = 1142;

	private static final Pattern VALUE_LIST = Pattern.compile("\\(\\s*\\.\\.\\.\\s*\\)");

	/** {@code `sample` . `orders`} */
	private static final Pattern SPACED_DOT = Pattern.compile("\\s*\\.\\s*(?=[`*\\w])");

	private DigestReader() {
	}

	/** 많은 시간을 쓴 순서. 권한이 없으면 null */
	static List<FoundQuery> read(Connection connection, String schema) throws SQLException {
		String sql = """
				SELECT DIGEST_TEXT, COUNT_STAR, AVG_TIMER_WAIT / 1e9, SUM_TIMER_WAIT / 1e9,
				       SUM_ROWS_EXAMINED DIV COUNT_STAR, SUM_ROWS_SENT DIV COUNT_STAR
				FROM performance_schema.events_statements_summary_by_digest
				WHERE SCHEMA_NAME = ? AND COUNT_STAR > 0
				  AND (DIGEST_TEXT LIKE 'SELECT %' OR DIGEST_TEXT LIKE 'WITH %' OR DIGEST_TEXT LIKE '( SELECT %')
				  AND DIGEST_TEXT NOT LIKE '%information_schema%' AND DIGEST_TEXT NOT LIKE '%performance_schema%'
				ORDER BY SUM_TIMER_WAIT DESC LIMIT ?""";
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1, schema);
			statement.setInt(2, LIMIT);
			List<FoundQuery> found = new ArrayList<>();
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					found.add(new FoundQuery(normalize(rs.getString(1), schema), "실행 통계", 0, false,
							new FoundQuery.Stats(rs.getLong(2), rs.getDouble(3), rs.getDouble(4), rs.getLong(5), rs.getLong(6))));
				}
			}
			return found;
		}
		catch (SQLException e) {
			if (e.getErrorCode() == DENIED) {
				return null;
			}
			throw e;
		}
	}

	static String normalize(String digest, String schema) {
		String sql = VALUE_LIST.matcher(digest).replaceAll("(?)");
		return SPACED_DOT.matcher(sql)
			.replaceAll(".")
			.replace("`" + schema + "`.", "")
			.replaceAll("\\s+,", ",")
			.replaceAll("\\(\\s+", "(")
			.replaceAll("\\s+\\)", ")")
			.replaceAll("(?i)\\b(COUNT|SUM|AVG|MIN|MAX|DATE|DATE_FORMAT|UPPER|LOWER|YEAR|MONTH|RAND|CONCAT)\\s+\\(", "$1(")
			.strip();
	}

}
