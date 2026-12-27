package com.querysentinel.advisor;

import com.querysentinel.common.DdlSyntax;
import com.querysentinel.common.InvalidSqlException;
import com.querysentinel.query.SelectParser;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 샌드박스에서 실행하기 전에 반드시 통과해야 하는 검사. 허용한 형태만 통과시키고 나머지는 모두 거부한다.
 */
@Component
public class SuggestionGuard {

	static final String ONE_INDEX_ONLY = "인덱스를 추가하는 문장만 허용합니다. 두 문장은 서로 다른 테이블일 때만 받습니다.";

	private static final Pattern ALTER_ADD_INDEX = DdlSyntax.alterTable(DdlSyntax.ADD_INDEX);

	/** @return 거부 사유. 통과하면 null */
	public String check(String originalSql, String ddl, String rewrittenSql) {
		Set<String> allowedTables = SelectParser.parse(originalSql).tables();
		if (ddl != null) {
			List<String> tables = indexedTables(ddl);
			if (tables.isEmpty()) {
				return ONE_INDEX_ONLY;
			}
			for (String table : tables) {
				if (!allowedTables.contains(table)) {
					return "원래 쿼리에 없는 테이블입니다: " + table;
				}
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

	/** 인덱스를 추가하는 문장이 하나이거나, 서로 다른 테이블에 둘이면 그 테이블 이름들. 아니면 비어 있다. */
	public List<String> indexedTables(String ddl) {
		List<String> tables = DdlSyntax.statements(ddl).stream().map(this::indexedTable).toList();
		return tables.size() > 2 || tables.stream().anyMatch(Objects::isNull) || tables.stream().distinct().count() != tables.size() ? List.of() : tables;
	}

	static boolean isFunctionIndex(String ddl) {
		return DdlSyntax.CREATE_FUNCTION_INDEX.matcher(ddl.strip()).matches();
	}

	/** 인덱스를 추가하는 문장 하나면 그 테이블 이름, 아니면 null */
	public String indexedTable(String ddl) {
		for (Pattern pattern : List.of(DdlSyntax.CREATE_INDEX, DdlSyntax.CREATE_FUNCTION_INDEX, ALTER_ADD_INDEX)) {
			Matcher matcher = pattern.matcher(ddl.strip());
			if (matcher.matches()) {
				return DdlSyntax.tableName(matcher.group(1));
			}
		}
		return null;
	}

}
