package com.querysentinel.common;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Oracle 문법과 도구 안의 표기를 서로 바꾼다. 도구 안의 이름은 소문자이고 Oracle에는 대문자로 적는다.
 * shortcut: 따옴표로 소문자를 섞어 만든 이름은 지원하지 않는다. 필요하면 도구 안 표기에 대소문자를 남겨야 한다
 */
final class OracleSyntax {

	/** 조회문 안에서도 밖에 영향을 주는 것: 내장 패키지, 원격 접속, 잠금, 시퀀스, PL/SQL, 대체 인용 */
	private static final Pattern FORBIDDEN = Pattern.compile("\\b(DBMS_\\w+|UTL_\\w+|CTX_\\w+|APEX_\\w+|OWA\\w*|HTTPURITYPE|DBURITYPE"
			+ "|XDBURITYPE|SYS_DBURIGEN|FOR\\s+UPDATE|NEXTVAL|WITH\\s+(FUNCTION|PROCEDURE))\\b|@|(?<![\\w$#])N?Q'",
			Pattern.CASE_INSENSITIVE);

	private static final Pattern QUOTED = Pattern.compile("'(?:[^'\\\\]|\\\\.|'')*'|`[^`]*`");

	private OracleSyntax() {
	}

	static String read(String sql) {
		if (FORBIDDEN.matcher(sql).results().anyMatch(found -> found.group().endsWith("'"))) {
			throw new InvalidSqlException("q'...' 표기는 지원하지 않습니다.");
		}
		StringBuilder result = new StringBuilder();
		for (int i = 0; i < sql.length(); i++) {
			char c = sql.charAt(i);
			if (c == '`') {
				throw new InvalidSqlException("Oracle에서는 이름을 `가 아니라 \"로 감쌉니다.");
			}
			if (c != '\'' && c != '"') {
				result.append(c);
				continue;
			}
			int end = SqlServerSyntax.quoteEnd(sql, i, c);
			String body = sql.substring(i + 1, end);
			if (c == '\'') {
				result.append('\'').append(body.replace("\\", "\\\\")).append('\'');
			}
			else if (!body.matches("[A-Z0-9_$#]+")) {
				throw new InvalidSqlException("따옴표 안의 이름은 대문자만 지원합니다: " + body);
			}
			else {
				result.append('`').append(body.toLowerCase(Locale.ROOT)).append('`');
			}
			i = end;
		}
		var forbidden = FORBIDDEN.matcher(QUOTED.matcher(result).replaceAll(" "));
		if (forbidden.find()) {
			throw new InvalidSqlException("허용하지 않는 구문입니다: " + forbidden.group());
		}
		return result.toString();
	}

	static String write(String sql) {
		return SqlServerSyntax.write(sql, name -> "\"" + name.toUpperCase(Locale.ROOT) + "\"");
	}

	static List<String> ddl(String ddl) {
		return SqlServerSyntax.ddl(ddl, OracleSyntax::write, false);
	}

}
