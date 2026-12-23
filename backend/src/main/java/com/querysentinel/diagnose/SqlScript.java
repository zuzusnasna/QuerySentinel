package com.querysentinel.diagnose;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** SQL 파일을 문장으로 나누고, 괄호 안의 목록을 항목으로 나눈다. */
final class SqlScript {

	/** @param offset 파일에서 문장이 시작하는 위치 */
	record Statement(String sql, int offset) {
	}

	/** PostgreSQL의 {@code $$ .. $$}, {@code $body$ .. $body$} */
	private static final Pattern DOLLAR_QUOTE = Pattern.compile("\\$(?:[A-Za-z_]\\w*)?\\$");

	private SqlScript() {
	}

	/** 주석을 지우고 따옴표 밖의 {@code ;}에서 나눈다. */
	static List<Statement> split(String script) {
		List<Statement> statements = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		int start = -1;
		for (int i = 0; i < script.length(); i++) {
			char c = script.charAt(i);
			int commentEnd = commentEnd(script, i);
			if (commentEnd > i) {
				current.append(' ');
				i = commentEnd - 1;
				continue;
			}
			Matcher dollar = DOLLAR_QUOTE.matcher(script).region(i, script.length());
			int body = c == '$' && dollar.lookingAt() ? script.indexOf(dollar.group(), dollar.end()) : -1;
			if (body > 0) {
				// 함수 본문 안의 ;에서 나누지 않는다
				current.append("''");
				i = body + dollar.group().length() - 1;
				continue;
			}
			if (c == ';') {
				add(statements, current, start);
				start = -1;
				continue;
			}
			if (start < 0 && !Character.isWhitespace(c)) {
				start = i;
			}
			if (c == '\'' || c == '"' || c == '`') {
				int end = quoteEnd(script, i);
				current.append(script, i, end);
				i = end - 1;
				continue;
			}
			current.append(c);
		}
		add(statements, current, start);
		return statements;
	}

	private static void add(List<Statement> statements, StringBuilder current, int start) {
		if (!current.toString().isBlank()) {
			statements.add(new Statement(current.toString().strip(), Math.max(start, 0)));
		}
		current.setLength(0);
	}

	private static int commentEnd(String text, int at) {
		if (text.startsWith("/*", at)) {
			int end = text.indexOf("*/", at + 2);
			return end < 0 ? text.length() : end + 2;
		}
		// #{값}은 MyBatis의 파라미터고, #>는 PostgreSQL의 JSON 연산자다
		boolean line = text.charAt(at) == '#' && !text.startsWith("#{", at) && !text.startsWith("#>", at)
				|| text.startsWith("--", at) && (at + 2 == text.length() || Character.isWhitespace(text.charAt(at + 2)));
		if (!line) {
			return at;
		}
		int end = text.indexOf('\n', at);
		return end < 0 ? text.length() : end;
	}

	/** 닫는 따옴표 다음 위치. 닫지 않았으면 끝 */
	static int quoteEnd(String text, int start) {
		char quote = text.charAt(start);
		for (int i = start + 1; i < text.length(); i++) {
			if (text.charAt(i) == '\\' && quote != '`') {
				i++;
			}
			else if (text.charAt(i) == quote) {
				return i + 1;
			}
		}
		return text.length();
	}

	/** open 위치의 괄호와 짝이 되는 닫는 괄호의 위치. 없으면 -1 */
	static int closing(String text, int open) {
		int depth = 0;
		for (int i = open; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '\'' || c == '"' || c == '`') {
				i = quoteEnd(text, i) - 1;
			}
			else if (c == '(') {
				depth++;
			}
			else if (c == ')' && --depth == 0) {
				return i;
			}
		}
		return -1;
	}

	/** 괄호와 따옴표 밖의 쉼표에서 나눈다. */
	static List<String> items(String list) {
		List<String> items = new ArrayList<>();
		int depth = 0;
		int from = 0;
		for (int i = 0; i < list.length(); i++) {
			char c = list.charAt(i);
			if (c == '\'' || c == '"' || c == '`') {
				i = quoteEnd(list, i) - 1;
			}
			else if (c == '(') {
				depth++;
			}
			else if (c == ')') {
				depth--;
			}
			else if (c == ',' && depth == 0) {
				items.add(list.substring(from, i).strip());
				from = i + 1;
			}
		}
		items.add(list.substring(from).strip());
		return items.stream().filter(item -> !item.isEmpty()).toList();
	}

}
