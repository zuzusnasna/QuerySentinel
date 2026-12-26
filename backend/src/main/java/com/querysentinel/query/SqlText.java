package com.querysentinel.query;

import com.querysentinel.common.InvalidSqlException;
import java.math.BigDecimal;
import java.util.List;

/** SQL을 문자 단위로 훑어 문자열 리터럴 안과 밖을 구분한다. */
public final class SqlText {

	private SqlText() {
	}

	/** 문자열 리터럴의 내용을 공백으로 지운 SQL. 길이와 위치는 원본과 같다. */
	public static String maskLiterals(String sql) {
		StringBuilder masked = new StringBuilder(sql);
		char quote = 0;
		for (int i = 0; i < sql.length(); i++) {
			char c = sql.charAt(i);
			if (quote == 0) {
				if (c == '\'' || c == '"' || c == '`') {
					quote = c;
				}
				continue;
			}
			if (c == '\\' && quote != '`' && i + 1 < sql.length()) {
				masked.setCharAt(i, ' ');
				masked.setCharAt(++i, ' ');
			}
			else if (c == quote) {
				quote = 0;
			}
			else if (quote != '`') {
				masked.setCharAt(i, ' ');
			}
		}
		if (quote != 0) {
			throw new InvalidSqlException("닫히지 않은 따옴표가 있습니다.");
		}
		return masked.toString();
	}

	/**
	 * 문자열 리터럴을 모두 작은따옴표와 {@code ''} 이스케이프로 통일한다. MySQL에서 의미는 같고,
	 * 파서가 큰따옴표 문자열을 컬럼으로 오해하거나 {@code \\'}에서 실패하지 않는다.
	 */
	public static String normalizeQuotes(String sql) {
		StringBuilder result = new StringBuilder();
		char quote = 0;
		for (int i = 0; i < sql.length(); i++) {
			char c = sql.charAt(i);
			if (quote == 0) {
				quote = c == '\'' || c == '"' || c == '`' ? c : 0;
				result.append(c == '"' ? '\'' : c);
				continue;
			}
			char next = i + 1 < sql.length() ? sql.charAt(i + 1) : 0;
			if (quote != '`' && c == '\\') {
				result.append(next == '\'' ? "''" : next == '"' ? "\"" : "\\" + next);
				i++;
			}
			else if (c == quote && next == quote) {
				result.append(quote == '"' ? "\"" : "" + c + c);
				i++;
			}
			else if (c == quote) {
				result.append(c == '"' ? '\'' : c);
				quote = 0;
			}
			else {
				result.append(quote == '"' && c == '\'' ? "''" : c);
			}
		}
		return result.toString();
	}

	/** {@code ?} 자리에 값을 리터럴로 채운다. 숫자는 그대로, 나머지는 이스케이프한 문자열로 넣는다. */
	public static String bind(String sql, List<Object> params) {
		String masked = maskLiterals(sql);
		StringBuilder bound = new StringBuilder();
		int used = 0;
		boolean inIdentifier = false;
		for (int i = 0; i < sql.length(); i++) {
			char c = masked.charAt(i);
			if (c == '`') {
				inIdentifier = !inIdentifier;
			}
			if (c != '?' || inIdentifier) {
				bound.append(sql.charAt(i));
				continue;
			}
			if (used == params.size()) {
				throw new InvalidSqlException("? 개수보다 파라미터가 적습니다.");
			}
			bound.append(literal(params.get(used++)));
		}
		if (used != params.size()) {
			throw new InvalidSqlException("? 개수(" + used + ")와 파라미터 개수(" + params.size() + ")가 다릅니다.");
		}
		return bound.toString();
	}

	private static String literal(Object value) {
		if (value == null) {
			return "NULL";
		}
		if (value instanceof Number number) {
			return new BigDecimal(number.toString()).toPlainString();
		}
		if (value instanceof Boolean bool) {
			return bool ? "TRUE" : "FALSE";
		}
		if (value instanceof String text) {
			return "'" + text.replace("\\", "\\\\").replace("'", "''") + "'";
		}
		throw new InvalidSqlException("파라미터는 숫자, 문자열, 불리언, null만 쓸 수 있습니다.");
	}

}
