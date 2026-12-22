package com.querysentinel.advisor;

import com.querysentinel.query.InvalidSqlException;
import com.querysentinel.query.SelectParser;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 샌드박스에서 실행하기 전에 반드시 통과해야 하는 검사. 허용한 형태만 통과시키고 나머지는 모두 거부한다.
 */
@Component
public class SuggestionGuard {

	private static final String NAME = "(?:`[A-Za-z0-9_$]+`|[A-Za-z0-9_$]+)";

	private static final String COLUMN = NAME + "(?:\\s*\\(\\s*\\d+\\s*\\))?(?:\\s+(?:ASC|DESC))?";

	private static final String COLUMNS = "\\(\\s*" + COLUMN + "(?:\\s*,\\s*" + COLUMN + ")*\\s*\\)";

	private static final Pattern CREATE_INDEX = Pattern
		.compile("CREATE\\s+(?:UNIQUE\\s+)?INDEX\\s+" + NAME + "\\s+ON\\s+(" + NAME + ")\\s*" + COLUMNS,
				Pattern.CASE_INSENSITIVE);

	private static final Pattern ADD_INDEX = Pattern
		.compile("ALTER\\s+TABLE\\s+(" + NAME + ")\\s+ADD\\s+(?:UNIQUE\\s+)?INDEX\\s+" + NAME + "\\s*" + COLUMNS,
				Pattern.CASE_INSENSITIVE);

	/** @return 거부 사유. 통과하면 null */
	public String check(String originalSql, String ddl, String rewrittenSql) {
		Set<String> allowedTables = SelectParser.parse(originalSql).tables();
		if (ddl != null) {
			String table = indexedTable(ddl);
			if (table == null) {
				return "인덱스를 추가하는 문장 하나만 허용합니다.";
			}
			if (!allowedTables.contains(table)) {
				return "원래 쿼리에 없는 테이블입니다: " + table;
			}
		}
		if (rewrittenSql != null) {
			try {
				Set<String> tables = SelectParser.parse(rewrittenSql).tables();
				if (!allowedTables.containsAll(tables)) {
					return "원래 쿼리에 없는 테이블을 조회합니다: " + tables;
				}
			}
			catch (InvalidSqlException e) {
				return e.getMessage();
			}
		}
		return null;
	}

	private String indexedTable(String ddl) {
		for (Pattern pattern : new Pattern[] { CREATE_INDEX, ADD_INDEX }) {
			Matcher matcher = pattern.matcher(ddl.strip());
			if (matcher.matches()) {
				return matcher.group(1).replace("`", "").toLowerCase(Locale.ROOT);
			}
		}
		return null;
	}

}
