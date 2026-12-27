package com.querysentinel.diagnose;

import com.querysentinel.common.Engine;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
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

	/** 많은 시간을 쓴 순서. 권한이 없으면 null. 테이블을 읽지 않는 문장(SELECT 1, SELECT @@...)은 진단 대상이 아니다. */
	static List<FoundQuery> read(Connection connection, String schema) throws SQLException {
		Engine engine = Engine.of(connection);
		if (engine == Engine.POSTGRES) {
			return readPostgres(connection, schema);
		}
		// shortcut: dm_exec_query_stats의 문장에는 값이 그대로 남아, 가리는 처리를 만들기 전에는 읽지 않는다
		if (engine == Engine.SQLSERVER) {
			return null;
		}
		// MariaDB는 기본값이 OFF이고, 꺼져 있으면 오류 없이 빈 표를 돌려준다
		if (engine == Engine.MARIADB) {
			try (Statement statement = connection.createStatement();
					ResultSet rs = statement.executeQuery("SELECT @@performance_schema")) {
				rs.next();
				if (!rs.getBoolean(1)) {
					return null;
				}
			}
		}
		String sql = """
				SELECT DIGEST_TEXT, COUNT_STAR, AVG_TIMER_WAIT / 1e9, SUM_TIMER_WAIT / 1e9,
				       SUM_ROWS_EXAMINED DIV COUNT_STAR, SUM_ROWS_SENT DIV COUNT_STAR
				FROM performance_schema.events_statements_summary_by_digest
				WHERE SCHEMA_NAME = ? AND COUNT_STAR > 0
				  AND (DIGEST_TEXT LIKE 'SELECT %' OR DIGEST_TEXT LIKE 'WITH %' OR DIGEST_TEXT LIKE '( SELECT %')
				  AND DIGEST_TEXT LIKE '% FROM %'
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

	/** pg_stat_statements는 읽은 행 수를 기록하지 않아 0으로 둔다. 확장이 없거나 볼 권한이 없으면 null */
	private static List<FoundQuery> readPostgres(Connection connection, String schema) throws SQLException {
		String extension;
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT quote_ident(n.nspname) FROM pg_extension e "
						+ "JOIN pg_namespace n ON n.oid = e.extnamespace WHERE e.extname = 'pg_stat_statements'")) {
			if (!rs.next()) {
				return null;
			}
			extension = rs.getString(1);
		}
		String sql = """
				SELECT query, sum(calls), sum(total_exec_time) / sum(calls), sum(total_exec_time), sum(rows) / sum(calls)
				FROM %s.pg_stat_statements
				WHERE dbid = (SELECT oid FROM pg_database WHERE datname = current_database()) AND calls > 0
				  AND query ~* '^\\s*\\(?\\s*(SELECT|WITH)\\s' AND query ~* '\\mFROM\\M' AND query !~* '\\m(pg_\\w+|information_schema)\\M'
				  AND query <> '<insufficient privilege>'
				GROUP BY query ORDER BY 4 DESC LIMIT ?""".formatted(extension);
		List<FoundQuery> found = new ArrayList<>();
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setInt(1, LIMIT);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					found.add(new FoundQuery(normalizePostgres(rs.getString(1), schema), "실행 통계", 0, false,
							new FoundQuery.Stats(rs.getLong(2), rs.getDouble(3), rs.getDouble(4), 0, rs.getLong(5))));
				}
			}
			return found;
		}
		catch (SQLException e) {
			// 확장을 만들었어도 shared_preload_libraries에 없으면 55000 오류가 난다
			if ("55000".equals(e.getSQLState()) || "42501".equals(e.getSQLState())) {
				return null;
			}
			throw e;
		}
	}

	/** pg_stat_statements의 {@code $1} 표기와 스키마 이름을 걷어 낸다. */
	static String normalizePostgres(String text, String schema) {
		String query = SqlScript.split(text).stream().map(SqlScript.Statement::sql).findFirst().orElse("");
		return Placeholders.normalize(query)
			.replace("\"" + schema + "\".", "")
			.replaceAll("(?i)\\b(FROM|JOIN)\\s+" + Pattern.quote(schema) + "\\.", "$1 ");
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
