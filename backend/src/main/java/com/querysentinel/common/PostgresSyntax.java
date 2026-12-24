package com.querysentinel.common;

import com.querysentinel.query.InvalidSqlException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** PostgreSQL 문법과 도구 안의 표기를 서로 바꾼다. */
final class PostgresSyntax {

	private static final String NAME = DdlSyntax.NAME;

	private static final Pattern DOLLAR_QUOTE = Pattern.compile("\\$(?:[A-Za-z_]\\w*)?\\$");

	/** {@code E'..'}, {@code U&'..'}, {@code U&".."}. 이스케이프 규칙이 달라 다르게 읽힐 수 있다. */
	private static final Pattern ESCAPE_PREFIX = Pattern.compile("(?<![\\w$])(?:E|U&)$", Pattern.CASE_INSENSITIVE);

	private static final Pattern DROP_INDEX = DdlSyntax.compile("DROP\\s+INDEX\\s+(" + NAME + ")\\s+ON\\s+" + NAME);

	private static final Pattern ALTER = Pattern.compile("ALTER\\s+TABLE\\s+(" + NAME + ")\\s+(.+)",
			Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

	private static final Pattern ADD_INDEX = DdlSyntax
		.compile("ADD\\s+(UNIQUE\\s+)?(?:INDEX|KEY)\\s+(" + NAME + ")\\s*(\\(.+\\))");

	private static final Pattern DROP_KEY = DdlSyntax.compile("DROP\\s+(?:INDEX|KEY)\\s+(" + NAME + ")");

	private static final Pattern RENAME_KEY = DdlSyntax
		.compile("RENAME\\s+(?:INDEX|KEY)\\s+(" + NAME + ")\\s+TO\\s+(" + NAME + ")");

	private static final Pattern MYSQL_ONLY = DdlSyntax
		.compile("ALTER\\s+INDEX\\b.*|MODIFY\\b.*|.*\\bUNSIGNED\\b.*");

	private PostgresSyntax() {
	}

	/**
	 * PostgreSQL의 문자열에서 {@code \}는 보통 글자다. MySQL처럼 읽으면 문자열이 끝나는 곳을 잘못 볼 수 있으므로
	 * 여기서 {@code \\}로 바꿔 둔다.
	 */
	static String read(String sql) {
		StringBuilder result = new StringBuilder();
		for (int i = 0; i < sql.length(); i++) {
			char c = sql.charAt(i);
			if (c == '`') {
				throw new InvalidSqlException("PostgreSQL에서는 이름을 `가 아니라 \"로 감쌉니다.");
			}
			if (c == '$' && DOLLAR_QUOTE.matcher(sql).region(i, sql.length()).lookingAt()) {
				throw new InvalidSqlException("$$ 문자열은 쓸 수 없습니다. 작은따옴표를 쓰세요.");
			}
			if (c != '\'' && c != '"') {
				result.append(c);
				continue;
			}
			if (ESCAPE_PREFIX.matcher(sql.substring(Math.max(0, i - 3), i)).find()) {
				throw new InvalidSqlException("E'', U&'' 문자열은 쓸 수 없습니다. 이스케이프 없는 작은따옴표를 쓰세요.");
			}
			int end = quoteEnd(sql, i);
			String body = sql.substring(i + 1, end);
			if (c == '\'') {
				result.append('\'').append(body.replace("\\", "\\\\")).append('\'');
			}
			else if (body.isEmpty() || body.contains("`") || body.contains("\"") || body.contains("\\")) {
				throw new InvalidSqlException("이름에 쓸 수 없는 글자가 있습니다: " + body);
			}
			else {
				result.append('`').append(body).append('`');
			}
			i = end;
		}
		return result.toString();
	}

	/** 닫는 따옴표의 위치. 두 번 쓴 따옴표는 글자다. */
	private static int quoteEnd(String sql, int start) {
		char quote = sql.charAt(start);
		for (int i = start + 1; i < sql.length(); i++) {
			if (sql.charAt(i) != quote) {
				continue;
			}
			if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) {
				i++;
				continue;
			}
			return i;
		}
		throw new InvalidSqlException("닫히지 않은 따옴표가 있습니다.");
	}

	static String write(String sql) {
		StringBuilder result = new StringBuilder();
		StringBuilder plain = new StringBuilder();
		char quote = 0;
		for (int i = 0; i < sql.length(); i++) {
			char c = sql.charAt(i);
			if (quote == 0) {
				if (c != '\'' && c != '`') {
					plain.append(c);
					continue;
				}
				result.append(functions(plain.toString()));
				plain.setLength(0);
				quote = c;
				result.append(c == '`' ? '"' : c);
			}
			else if (c == '\\' && quote == '\'' && i + 1 < sql.length()) {
				char next = sql.charAt(++i);
				result.append(next == '\\' ? "\\" : next == '\'' ? "''" : "\\" + next);
			}
			else if (c == quote) {
				quote = 0;
				result.append(c == '`' ? '"' : c);
			}
			else {
				result.append(c == '"' && quote == '`' ? "\"\"" : c);
			}
		}
		return result.append(functions(plain.toString())).toString();
	}

	/** 재작성 규칙과 LLM이 쓰는 MySQL 표현 */
	private static String functions(String sql) {
		return sql.replaceAll("(?i)\\bCURDATE\\(\\)", "CURRENT_DATE")
			.replaceAll("(?i)\\bINTERVAL\\s+(\\d+)\\s+(SECOND|MINUTE|HOUR|DAY|WEEK|MONTH|YEAR)\\b", "INTERVAL '$1 $2'");
	}

	/** PostgreSQL의 인덱스 이름은 스키마 안에서 유일해 지울 때 테이블을 적지 않고, ALTER TABLE로 더할 수 없다. */
	static List<String> ddl(String ddl) {
		String statement = ddl.strip();
		Matcher drop = DROP_INDEX.matcher(statement);
		if (drop.matches()) {
			return List.of(write("DROP INDEX " + drop.group(1)));
		}
		Matcher alter = ALTER.matcher(statement);
		if (!alter.matches()) {
			return List.of(write(statement));
		}
		List<String> statements = new ArrayList<>();
		for (String action : actions(alter.group(2))) {
			statements.add(write(alterAction(alter.group(1), action)));
		}
		return statements;
	}

	private static String alterAction(String table, String action) {
		Matcher add = ADD_INDEX.matcher(action);
		if (add.matches()) {
			return "CREATE " + (add.group(1) == null ? "" : "UNIQUE ") + "INDEX " + add.group(2) + " ON " + table + " " + add.group(3);
		}
		Matcher drop = DROP_KEY.matcher(action);
		if (drop.matches()) {
			return "DROP INDEX " + drop.group(1);
		}
		Matcher rename = RENAME_KEY.matcher(action);
		if (rename.matches()) {
			return "ALTER INDEX " + rename.group(1) + " RENAME TO " + rename.group(2);
		}
		if (MYSQL_ONLY.matcher(action).matches()) {
			throw new InvalidSqlException("PostgreSQL에 없는 문장입니다: " + action.toUpperCase(Locale.ROOT));
		}
		return "ALTER TABLE " + table + " " + action;
	}

	/** 괄호와 따옴표 밖의 쉼표에서 나눈다. */
	private static List<String> actions(String list) {
		List<String> actions = new ArrayList<>();
		int depth = 0;
		int from = 0;
		boolean quoted = false;
		for (int i = 0; i < list.length(); i++) {
			char c = list.charAt(i);
			if (c == '\'') {
				quoted = !quoted;
			}
			else if (!quoted && c == '(') {
				depth++;
			}
			else if (!quoted && c == ')') {
				depth--;
			}
			else if (!quoted && c == ',' && depth == 0) {
				actions.add(list.substring(from, i).strip());
				from = i + 1;
			}
		}
		actions.add(list.substring(from).strip());
		return actions;
	}

}
