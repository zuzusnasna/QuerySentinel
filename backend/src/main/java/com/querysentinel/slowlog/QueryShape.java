package com.querysentinel.slowlog;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 값을 모두 {@code ?}로 바꾼 쿼리와 그 값.
 * @param sql 주석과 겹친 공백을 뺀 쿼리
 */
record QueryShape(String sql, List<Param> params) {

	/** @param value 개인정보일 수 있어 가렸으면(masked) null */
	record Param(Object value, boolean masked, String type) {

		private static final Param HIDDEN_TEXT = new Param(null, true, "text");

		static Param text(String text) {
			return VISIBLE_TEXT.matcher(text).matches() ? new Param(text, false, "text") : HIDDEN_TEXT;
		}

		static Param number(String text) {
			boolean masked = text.chars().filter(Character::isDigit).count() >= MASKED_DIGITS;
			return new Param(masked ? null : new BigDecimal(text), masked, "number");
		}

	}

	/** 날짜와 시각, 날짜 형식(%Y-%m-%d), 빈 문자열만 보여준다. 나머지 문자열은 이름이나 이메일일 수 있다. */
	private static final Pattern VISIBLE_TEXT = Pattern
		.compile("|\\d{4}-\\d{2}-\\d{2}([ T]\\d{2}:\\d{2}(:\\d{2}(\\.\\d{1,6})?)?)?|(%[YymcdeHhiIsSMDjT][-/:. ]?)+");

	/** 전화번호나 주민등록번호일 수 있는 자릿수 */
	private static final int MASKED_DIGITS = 8;

	private static final Pattern NUMBER = Pattern.compile("(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d{1,2})?(?![\\w$])");

	private static final Pattern WORD = Pattern.compile("[\\w$\\x{80}-\\x{10FFFF}]+");

	private static final Pattern VALUE_LIST = Pattern.compile("\\( ?\\?(?: ?, ?\\?)+ ?\\)");

	/** 값이 이보다 많은 쿼리는 사람이 채울 수 없다. */
	private static final int MAX_PARAMS = 100;

	/** @return 뜻을 바꾸지 않고 값을 뺄 수 없는 쿼리면 null (16진수, 힌트 주석, 닫히지 않은 따옴표 등) */
	static QueryShape of(String text) {
		StringBuilder sql = new StringBuilder();
		List<Param> params = new ArrayList<>();
		var number = NUMBER.matcher(text);
		var word = WORD.matcher(text);
		int i = 0;
		while (i < text.length()) {
			char c = text.charAt(i);
			int end;
			if (Character.isWhitespace(c)) {
				end = i + 1;
				space(sql);
			}
			else if (c == '#' || isLineComment(text, i)) {
				end = text.indexOf('\n', i);
				end = end < 0 ? text.length() : end;
			}
			else if (text.startsWith("/*", i)) {
				end = text.indexOf("*/", i + 2) + 2;
				if (end < 2 || text.startsWith("/*+", i) || text.startsWith("/*!", i)) {
					return null;
				}
				space(sql);
			}
			else if (c == '`' || c == '\'' || c == '"') {
				end = closing(text, i);
				if (end < 0) {
					return null;
				}
				if (c == '`') {
					sql.append(text, i, end);
				}
				else {
					sql.append('?');
					params.add(Param.text(text.substring(i + 1, end - 1)));
				}
			}
			else if (isNumberStart(text, i) && number.region(i, text.length()).lookingAt()) {
				end = number.end();
				sql.append('?');
				params.add(Param.number(number.group()));
			}
			else if (word.region(i, text.length()).lookingAt()) {
				end = word.end();
				String found = word.group();
				boolean quoted = end < text.length() && (text.charAt(end) == '\'' || text.charAt(end) == '"');
				if (found.matches("0[xXbB][0-9a-fA-F]+") || (quoted && found.matches("[xXbB]|_\\w+"))
						|| found.equalsIgnoreCase("_binary")) {
					return null;
				}
				sql.append(found);
			}
			else {
				end = i + 1;
				sql.append(c);
			}
			i = end;
		}
		String result = sql.toString().strip();
		if (result.endsWith(";")) {
			result = result.substring(0, result.length() - 1).stripTrailing();
		}
		return params.size() > MAX_PARAMS ? null : new QueryShape(result, params);
	}

	/** 값의 개수만 다른 IN 목록도 같은 쿼리로 묶는다. */
	String fingerprint() {
		return VALUE_LIST.matcher(sql).replaceAll("(?+)");
	}

	private static void space(StringBuilder sql) {
		if (!sql.isEmpty() && sql.charAt(sql.length() - 1) != ' ') {
			sql.append(' ');
		}
	}

	private static boolean isLineComment(String text, int i) {
		return text.startsWith("--", i) && (i + 2 == text.length() || Character.isWhitespace(text.charAt(i + 2)));
	}

	/** {@code t.1}의 점처럼 이름에 이어진 것은 숫자가 아니다. */
	private static boolean isNumberStart(String text, int i) {
		char c = text.charAt(i);
		return Character.isDigit(c) || (c == '.' && (i == 0 || !WORD.matcher(text.substring(i - 1, i)).matches()
				&& text.charAt(i - 1) != '`'));
	}

	/** 닫는 따옴표 다음 위치. 없으면 -1 */
	private static int closing(String text, int start) {
		char quote = text.charAt(start);
		for (int i = start + 1; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '\\' && quote != '`') {
				i++;
			}
			else if (c == quote) {
				if (i + 1 < text.length() && text.charAt(i + 1) == quote) {
					i++;
				}
				else {
					return i + 1;
				}
			}
		}
		return -1;
	}

}
