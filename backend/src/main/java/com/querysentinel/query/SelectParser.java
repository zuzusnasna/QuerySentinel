package com.querysentinel.query;

import com.querysentinel.common.InvalidSqlException;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.util.TablesNamesFinder;

/** 실행해도 되는 단일 SELECT인지 검사하고 구문 트리로 바꾼다. DB에 보내는 모든 쿼리는 여기를 거친다. */
public final class SelectParser {

	private static final Pattern COMMENT = Pattern.compile("/\\*|\\*/|--|#");

	private static final Pattern FORBIDDEN = Pattern.compile(
			"\\b(INTO|LOCK\\s+IN\\s+SHARE\\s+MODE|FOR\\s+(NO\\s+KEY\\s+UPDATE|KEY\\s+SHARE|UPDATE|SHARE))\\b"
					+ "|\\b(SLEEP|BENCHMARK|GET_LOCK|RELEASE_LOCK|RELEASE_ALL_LOCKS|LOAD_FILE)\\s*\\("
					// PostgreSQL의 서버 관리, 파일, 다른 서버 접속 함수. 이름을 따옴표로 감싸도 부를 수 있다
					+ "|\\b(PG_\\w+|LO_\\w+|DBLINK\\w*|SET_CONFIG|NEXTVAL|SETVAL|\\w+_TO_XML\\w*)`?\\s*\\("
					// WITH 안에서 데이터를 바꾸는 문장
					+ "|\\(\\s*(UPDATE\\s+[\\w`]|DELETE\\s+FROM\\b|MERGE\\b)"
					// 사용자 변수. jsonb와 배열의 포함 연산자(@>, <@)는 허용한다
					+ "|(?<!<)@(?!>)|<@(?!\\s)",
			Pattern.CASE_INSENSITIVE);

	/** 사람이 쓴 SQL은 괄호를 이만큼 겹치지 않는다. 깊은 괄호는 파서가 오래 붙잡는다 */
	private static final int MAX_DEPTH = 100;

	private SelectParser() {
	}

	public record Parsed(String sql, Select select, Set<String> tables) {
	}

	public static Parsed parse(String input) {
		String sql = input.strip();
		if (sql.endsWith(";")) {
			sql = sql.substring(0, sql.length() - 1).stripTrailing();
		}
		String masked = SqlText.maskLiterals(sql);
		if (masked.contains(";")) {
			throw new InvalidSqlException("한 번에 하나의 문장만 쓸 수 있습니다.");
		}
		if (COMMENT.matcher(masked).find()) {
			throw new InvalidSqlException("주석(/* */, --, #)은 쓸 수 없습니다.");
		}
		var forbidden = FORBIDDEN.matcher(masked);
		if (forbidden.find()) {
			throw new InvalidSqlException("허용하지 않는 구문입니다: " + forbidden.group().strip());
		}
		if (depth(masked) > MAX_DEPTH) {
			throw new InvalidSqlException("괄호가 너무 깊게 겹쳤습니다.");
		}
		sql = SqlText.normalizeQuotes(sql);
		// 파서와 트리 순회는 재귀라서 아주 긴 OR이나 연산은 스택을 넘긴다
		try {
			return select(sql);
		}
		catch (StackOverflowError e) {
			throw new InvalidSqlException("SQL이 너무 길거나 복잡해 해석할 수 없습니다.");
		}
	}

	private static int depth(String masked) {
		int depth = 0;
		int deepest = 0;
		for (int i = 0; i < masked.length(); i++) {
			char c = masked.charAt(i);
			depth += c == '(' ? 1 : c == ')' ? -1 : 0;
			deepest = Math.max(deepest, depth);
		}
		return deepest;
	}

	private static Parsed select(String sql) {
		if (!(parseStatement(sql) instanceof Select select)) {
			throw new InvalidSqlException("SELECT 문만 등록할 수 있습니다.");
		}
		Set<String> tables = new TreeSet<>();
		for (String name : new TablesNamesFinder<Void>().getTables((Statement) select)) {
			if (name.contains(".")) {
				throw new InvalidSqlException("테이블 이름에 스키마를 붙일 수 없습니다: " + name);
			}
			tables.add(name.replace("`", "").toLowerCase(Locale.ROOT));
		}
		if (tables.isEmpty()) {
			throw new InvalidSqlException("테이블을 조회하는 SELECT만 등록할 수 있습니다.");
		}
		return new Parsed(sql, select, tables);
	}

	private static Statement parseStatement(String sql) {
		try {
			return CCJSqlParserUtil.parse(sql);
		}
		catch (JSQLParserException e) {
			throw new InvalidSqlException("SQL을 해석할 수 없습니다. 문법을 확인하세요.");
		}
	}

}
