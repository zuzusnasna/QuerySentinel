package com.querysentinel.diagnose;

import java.util.regex.Pattern;

/** 언어와 라이브러리마다 다른 파라미터 표기를 {@code ?}로 통일한다. */
final class Placeholders {

	private static final String NAMED = ":?#\\{[^{}]*}|\\$\\{[^{}]*}|\\{[\\w.()\\[\\]]*}|(?<![:\\w]):[A-Za-z_]\\w*|\\?\\d+|\\$\\d+"
			+ "|%\\(\\w+\\)s|%[sdf]\\b|(?<![\\w@])@[A-Za-z_]\\w*";

	private static final Pattern PLACEHOLDER = Pattern.compile("'(?:" + NAMED + "|\\?)'|" + NAMED);

	private static final Pattern IN_LIST = Pattern.compile("(\\bIN)\\s*\\?", Pattern.CASE_INSENSITIVE);

	private Placeholders() {
	}

	static String normalize(String sql) {
		StringBuilder result = new StringBuilder();
		int i = 0;
		var placeholder = PLACEHOLDER.matcher(sql);
		while (i < sql.length()) {
			if (placeholder.region(i, sql.length()).useTransparentBounds(true).lookingAt()) {
				result.append('?');
				i = placeholder.end();
				continue;
			}
			char c = sql.charAt(i);
			// 따옴표 안의 콜론이나 중괄호는 파라미터가 아니다
			int end = c == '\'' || c == '"' || c == '`' ? SqlScript.quoteEnd(sql, i) : i + 1;
			result.append(sql, i, end);
			i = end;
		}
		return IN_LIST.matcher(result).replaceAll("$1 (?)").replaceAll("\\s+", " ").strip();
	}

}
