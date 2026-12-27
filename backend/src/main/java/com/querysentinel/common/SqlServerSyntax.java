package com.querysentinel.common;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** SQL Server(T-SQL) 문법과 도구 안의 표기를 서로 바꾼다. */
final class SqlServerSyntax {

	/**
	 * T-SQL은 {@code ;} 없이도 문장을 이어 쓸 수 있어, 파서가 별칭으로 읽은 낱말 뒤의 것이 DB에서는 새 문장이 된다.
	 * SELECT에 필요 없는 낱말과 잠금 힌트를 막는다. 마지막 방어선은 대상 계정의 읽기 전용 권한이다.
	 */
	private static final Pattern FORBIDDEN = Pattern.compile("\\b(EXEC|EXECUTE|INSERT|UPDATE|DELETE|MERGE|DROP|ALTER|CREATE|TRUNCATE|GRANT|REVOKE|DENY"
			+ "|SHUTDOWN|KILL|DBCC|BACKUP|RESTORE|DECLARE|SET|BEGIN|COMMIT|ROLLBACK|SAVE|USE|WAITFOR|OPENROWSET|OPENQUERY|OPENDATASOURCE"
			+ "|OPENXML|RAISERROR|THROW|PRINT|RECEIVE|SEND|BULK|RECONFIGURE|CHECKPOINT|NEXT\\s+VALUE|TABLOCKX?|XLOCK|UPDLOCK|HOLDLOCK|PAGLOCK)\\b"
			+ "|\\b(xp|sp)_\\w+", Pattern.CASE_INSENSITIVE);

	private static final Pattern QUOTED = Pattern.compile("'(?:[^'\\\\]|\\\\.|'')*'|`[^`]*`");

	private static final Pattern ALTER = Pattern.compile("ALTER\\s+TABLE\\s+(" + DdlSyntax.NAME + ")\\s+(.+)",
			Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

	private static final Pattern ADD_INDEX = DdlSyntax
		.compile("ADD\\s+(UNIQUE\\s+)?(?:INDEX|KEY)\\s+(" + DdlSyntax.NAME + ")\\s*(\\(.+\\))");

	private static final Pattern DROP_KEY = DdlSyntax.compile("DROP\\s+(?:INDEX|KEY)\\s+(" + DdlSyntax.NAME + ")");

	private SqlServerSyntax() {
	}

	/** {@code [이름]}과 {@code "이름"}은 {@code `}로, 문자열의 {@code \}는 {@code \\}로 바꾼다. */
	static String read(String sql) {
		StringBuilder result = new StringBuilder();
		for (int i = 0; i < sql.length(); i++) {
			char c = sql.charAt(i);
			if (c == '`') {
				throw new InvalidSqlException("SQL Server에서는 이름을 `가 아니라 [ ]로 감쌉니다.");
			}
			if (c != '\'' && c != '"' && c != '[') {
				result.append(c);
				continue;
			}
			int end = quoteEnd(sql, i, c == '[' ? ']' : c);
			String body = sql.substring(i + 1, end);
			if (c == '\'') {
				result.append('\'').append(body.replace("\\", "\\\\")).append('\'');
			}
			else if (body.isEmpty() || body.matches("(?s).*[`\"'\\[\\]\\\\].*")) {
				throw new InvalidSqlException("이름에 쓸 수 없는 글자가 있습니다: " + body);
			}
			else {
				result.append('`').append(body).append('`');
			}
			i = end;
		}
		var forbidden = FORBIDDEN.matcher(QUOTED.matcher(result).replaceAll(" "));
		if (forbidden.find()) {
			throw new InvalidSqlException("허용하지 않는 구문입니다: " + forbidden.group());
		}
		return result.toString();
	}

	private static int quoteEnd(String sql, int start, char close) {
		for (int i = start + 1; i < sql.length(); i++) {
			if (sql.charAt(i) != close) {
				continue;
			}
			if (i + 1 < sql.length() && sql.charAt(i + 1) == close) {
				i++;
				continue;
			}
			return i;
		}
		throw new InvalidSqlException("닫히지 않은 따옴표나 괄호가 있습니다.");
	}

	static String write(String sql) {
		StringBuilder result = new StringBuilder();
		char quote = 0;
		for (int i = 0; i < sql.length(); i++) {
			char c = sql.charAt(i);
			if (quote == 0) {
				quote = c == '\'' || c == '`' ? c : 0;
				result.append(c == '`' ? '[' : c);
			}
			else if (c == '\\' && quote == '\'' && i + 1 < sql.length()) {
				char next = sql.charAt(++i);
				result.append(next == '\\' ? "\\" : next == '\'' ? "''" : "\\" + next);
			}
			else if (c == quote) {
				quote = 0;
				result.append(c == '`' ? ']' : c);
			}
			else {
				result.append(c);
			}
		}
		return result.toString();
	}

	/** SQL Server에는 {@code ALTER TABLE ... ADD INDEX}가 없다. */
	static List<String> ddl(String ddl) {
		Matcher alter = ALTER.matcher(ddl.strip());
		if (!alter.matches()) {
			return List.of(write(ddl.strip()));
		}
		List<String> statements = new ArrayList<>();
		for (String action : alter.group(2).split(",\\s*(?=(?i:ADD|DROP)\\b)")) {
			Matcher add = ADD_INDEX.matcher(action.strip());
			Matcher drop = DROP_KEY.matcher(action.strip());
			if (add.matches()) {
				statements.add(write("CREATE " + (add.group(1) == null ? "" : "UNIQUE ") + "INDEX " + add.group(2) + " ON "
						+ alter.group(1) + " " + add.group(3)));
			}
			else if (drop.matches()) {
				statements.add(write("DROP INDEX " + drop.group(1) + " ON " + alter.group(1)));
			}
			else {
				statements.add(write("ALTER TABLE " + alter.group(1) + " " + action.strip()));
			}
		}
		return statements;
	}

}
