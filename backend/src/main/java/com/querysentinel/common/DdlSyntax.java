package com.querysentinel.common;

import java.util.List;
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

	/** 따옴표, 역슬래시, 세미콜론이 없는 글자 상수 */
	private static final String LITERAL = "'[^'\\\\;]*'";

	/**
	 * 함수 인덱스로 받는 식. 정해 둔 함수에 컬럼 이름 하나와 상수만 넣은 것이라 다른 함수, 서브쿼리는 들어갈 수 없다.
	 * 어떤 값에도 오류가 나지 않는 함수만 둔다. 형변환 인덱스는 숫자가 아닌 값의 INSERT를 실패시킨다.
	 * REPLACE는 글자를 지우는 것만 받아, 식의 길이가 늘어 INSERT가 실패하는 일이 없다.
	 */
	private static final String EXPRESSION = "(?:(?:TRIM|LTRIM|RTRIM|LOWER|UPPER|YEAR|MONTH|DAYOFMONTH|DAY|QUARTER|DATE)\\s*\\(\\s*" + NAME
			+ "\\s*\\)|EXTRACT\\s*\\(\\s*(?:YEAR|MONTH|DAY|QUARTER)\\s+FROM\\s+" + NAME + "\\s*\\)"
			+ "|TRIM\\s*\\(\\s*(?:LEADING|TRAILING)\\s+" + LITERAL + "\\s+FROM\\s+" + NAME + "\\s*\\)"
			+ "|(?:LTRIM|RTRIM|CONCAT)\\s*\\(\\s*" + NAME + "\\s*,\\s*" + LITERAL + "\\s*\\)"
			+ "|REPLACE\\s*\\(\\s*" + NAME + "\\s*,\\s*" + LITERAL + "\\s*,\\s*''\\s*\\)"
			+ "|(?:LEFT|RIGHT|SUBSTR|SUBSTRING)\\s*\\(\\s*" + NAME + "\\s*,\\s*\\d+(?:\\s*,\\s*\\d+)?\\s*\\))";

	/** MySQL 8.0.13 이상과 PostgreSQL이 함께 받는 모양. 그룹 1이 테이블 이름이다. */
	public static final Pattern CREATE_FUNCTION_INDEX = compile(
			"CREATE\\s+INDEX\\s+" + NAME + "\\s+ON\\s+(" + NAME + ")\\s*\\(\\s*\\(\\s*" + EXPRESSION + "\\s*\\)\\s*\\)");

	private DdlSyntax() {
	}

	/** {@code ALTER TABLE 테이블 작업, 작업...}. 그룹 1이 테이블 이름이다. */
	public static Pattern alterTable(String action) {
		return compile("ALTER\\s+TABLE\\s+(" + NAME + ")\\s+(?:" + action + ")(?:\\s*,\\s*(?:" + action + "))*");
	}

	/** 테이블 둘에 인덱스를 함께 만드는 수정안은 문장 두 개를 {@code ";\n"}로 잇는다. 빈 문장도 그대로 돌려줘 검사에서 걸리게 한다. */
	public static List<String> statements(String ddl) {
		return List.of(ddl.split(";\n", -1));
	}

	public static Pattern compile(String regex) {
		return Pattern.compile(regex, Pattern.CASE_INSENSITIVE);
	}

	public static String tableName(String identifier) {
		return identifier.replace("`", "").toLowerCase(Locale.ROOT);
	}

}
