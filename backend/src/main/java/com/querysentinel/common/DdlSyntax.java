package com.querysentinel.common;

import java.util.Locale;
import java.util.regex.Pattern;

/** 실행을 허용할 DDL의 문법 조각. 표현식, 주석, 스키마 이름, 여러 문장은 들어갈 수 없다. */
public final class DdlSyntax {

	public static final String NAME = "(?:`[A-Za-z0-9_$]+`|[A-Za-z0-9_$]+)";

	private static final String COLUMN = NAME + "(?:\\s*\\(\\s*\\d+\\s*\\))?(?:\\s+(?:text|bpchar)_pattern_ops)?(?:\\s+(?:ASC|DESC))?(?:\\s+NULLS\\s+(?:FIRST|LAST))?";

	/** 괄호로 묶은 인덱스 컬럼 목록 */
	public static final String COLUMNS = "\\(\\s*" + COLUMN + "(?:\\s*,\\s*" + COLUMN + ")*\\s*\\)";

	public static final String ADD_INDEX = "ADD\\s+(?:UNIQUE\\s+)?(?:INDEX|KEY)\\s+" + NAME + "\\s*" + COLUMNS;

	/** 그룹 1이 테이블 이름이다. */
	public static final Pattern CREATE_INDEX = compile(
			"CREATE\\s+(?:UNIQUE\\s+)?INDEX\\s+" + NAME + "\\s+ON\\s+(" + NAME + ")\\s*" + COLUMNS);

	private DdlSyntax() {
	}

	/** {@code ALTER TABLE 테이블 작업, 작업...}. 그룹 1이 테이블 이름이다. */
	public static Pattern alterTable(String action) {
		return compile("ALTER\\s+TABLE\\s+(" + NAME + ")\\s+(?:" + action + ")(?:\\s*,\\s*(?:" + action + "))*");
	}

	public static Pattern compile(String regex) {
		return Pattern.compile(regex, Pattern.CASE_INSENSITIVE);
	}

	public static String tableName(String identifier) {
		return identifier.replace("`", "").toLowerCase(Locale.ROOT);
	}

}
