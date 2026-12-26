package com.querysentinel.diagnose;

import com.querysentinel.diagnose.LiteralSqlScanner.Literal;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 프로젝트에서 찾은 모든 조회 쿼리. */
final class ProjectQueries {

	private static final Pattern REPOSITORY = Pattern
		.compile("\\binterface\\s++\\w++[^{]{0,500}?\\b\\w*Repository(?:Implementation)?\\s*<\\s*([\\w.]+)\\s*,[^{]{0,500}\\{");

	private static final Pattern METHOD = Pattern
		.compile("\\b((?:find|read|get|query|search|stream|count|exists)(?=\\w*?By[A-Z])\\w++)\\s*\\(");

	private static final Pattern JPQL_ANNOTATION = Pattern.compile("@(?:\\w+\\.)*(?:Query|NamedQuery)\\s*\\(");

	private static final Pattern ANNOTATED = Pattern.compile("@(?:\\w+\\.)*(?:Native)?Query\\b");

	private static final Pattern JPQL_CALL = Pattern.compile("\\bcreateQuery\\s*\\(\\s*$");

	private static final Pattern SQL_START = Pattern.compile("\\(?\\s*(SELECT|WITH)\\b.*", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

	private static final Pattern SYSTEM = Pattern.compile("\\b(information_schema|performance_schema|pg_catalog)\\s*\\.|\\b(?:FROM|JOIN)\\s+pg_\\w+", Pattern.CASE_INSENSITIVE);

	private static final Pattern LOCK = Pattern.compile(
			"\\s+(?:FOR\\s+(?:UPDATE|SHARE)(?:\\s+(?:NOWAIT|SKIP\\s+LOCKED))?|LOCK\\s+IN\\s+SHARE\\s+MODE)$", Pattern.CASE_INSENSITIVE);

	private static final Pattern SCHEMA_NAME = Pattern.compile("\\b(FROM|JOIN)\\s+`?\\w+`?\\.(?=[`\\w])", Pattern.CASE_INSENSITIVE);

	private static final int MAX_PARAMETERS = 2_000;

	private final JpaModel model;

	private final List<FoundQuery> found = new ArrayList<>();

	private int unsupported;

	ProjectQueries(List<SourceFile> files, JpaModel model) {
		this.model = model;
		for (FoundQuery query : new MyBatisScanner(files).scan()) {
			add(query.sql(), query.source(), query.line());
		}
		for (SourceFile file : files) {
			if (file.hasExtension("sql")) {
				SqlScript.split(file.text())
					.stream()
					.filter(statement -> SQL_START.matcher(statement.sql()).matches())
					.forEach(statement -> add(statement.sql(), file.path(), file.lineAt(statement.offset())));
			}
			else if (!file.hasExtension("xml")) {
				literals(file);
			}
			if (file.hasExtension("java", "kt") && !model.isEmpty()) {
				derived(file);
			}
		}
	}

	List<FoundQuery> found() {
		return found;
	}

	/** 쿼리인 것은 알지만 SQL로 바꾸지 못한 수 */
	int unsupported() {
		return unsupported;
	}

	/** 분석과 상관없는 주석, 잠금, 스키마 이름을 뗀다. DB 자체를 보는 쿼리는 뺀다. */
	private void add(String sql, String source, int line) {
		if (SYSTEM.matcher(sql).find()) {
			return;
		}
		String plain = SqlScript.split(sql).stream().map(SqlScript.Statement::sql).findFirst().orElse("");
		plain = LOCK.matcher(Placeholders.normalize(plain)).replaceFirst("");
		found.add(new FoundQuery(SCHEMA_NAME.matcher(plain).replaceAll("$1 "), source, line, false, null));
	}

	private void literals(SourceFile file) {
		boolean jvm = file.hasExtension("java", "kt");
		String text = jvm ? JavaText.withoutComments(file.text()) : file.text();
		int[] closings = jvm ? JavaText.closings(text) : null;
		for (Literal literal : LiteralSqlScanner.scan(file)) {
			if (literal.partial()) {
				unsupported++;
				continue;
			}
			if (jvm && isJpql(text, closings, literal.offset())) {
				JpqlConverter.convert(literal.text(), model)
					.ifPresentOrElse(sql -> found.add(new FoundQuery(sql, file.path(), file.lineAt(literal.offset()), true, null)),
							() -> unsupported++);
				continue;
			}
			String sql = literal.text().stripLeading().startsWith("<script>") ? MyBatisScanner.script(literal.text()) : literal.text();
			if (SQL_START.matcher(sql.strip()).matches()) {
				add(sql, file.path(), file.lineAt(literal.offset()));
			}
		}
	}

	private static boolean isJpql(String text, int[] closings, int offset) {
		if (JPQL_CALL.matcher(text.substring(Math.max(0, offset - 60), offset)).find()) {
			return true;
		}
		Matcher annotation = JPQL_ANNOTATION.matcher(text).region(Math.max(0, offset - 4000), offset);
		while (annotation.find()) {
			int end = closings[annotation.end() - 1];
			if (end > offset) {
				return !text.substring(annotation.start(), end).matches("(?s).*\\bnativeQuery\\s*=\\s*true.*");
			}
		}
		return false;
	}

	private void derived(SourceFile file) {
		String text = JavaText.withoutComments(file.text());
		int[] closings = JavaText.closings(text);
		Matcher repository = REPOSITORY.matcher(text);
		while (repository.find()) {
			String name = repository.group(1);
			JpaModel.Entity entity = model.entity(name.substring(name.lastIndexOf('.') + 1));
			int end = closings[repository.end() - 1];
			if (entity == null || end < 0) {
				continue;
			}
			int from = repository.end();
			String declarations = withoutBlocks(text, closings, from, end);
			Matcher method = METHOD.matcher(declarations);
			while (method.find()) {
				int open = from + method.end() - 1;
				int close = closings[open];
				// 파라미터 목록이 이보다 길 일은 없고, 뒤에 본문이 있으면 직접 구현한 default 메서드다
				if (close < 0 || close - open > MAX_PARAMETERS || hasBody(text, close)
						|| isAnnotated(declarations.substring(Math.max(0, method.start() - 4000), method.start()))) {
					continue;
				}
				DerivedQuery.convert(method.group(1), text.substring(open + 1, close), entity, model)
					.ifPresentOrElse(sql -> found.add(new FoundQuery(sql, file.path(), file.lineAt(from + method.start()), true, null)),
							() -> unsupported++);
			}
		}
	}

	/** 인터페이스 본문에서 중괄호 안을 지운다. default 메서드가 부르는 것은 선언이 아니다. 위치는 유지한다. */
	private static String withoutBlocks(String text, int[] closings, int from, int to) {
		StringBuilder plain = new StringBuilder(text.substring(from, to));
		for (int i = from; i < to; i++) {
			if (text.charAt(i) == '{' && closings[i] > i && closings[i] < to) {
				for (int at = i + 1; at < closings[i]; at++) {
					plain.setCharAt(at - from, ' ');
				}
				i = closings[i];
			}
		}
		return plain.toString();
	}

	private static boolean hasBody(String text, int close) {
		int next = close + 1;
		while (next < text.length() && Character.isWhitespace(text.charAt(next))) {
			next++;
		}
		return next < text.length() && text.charAt(next) == '{';
	}

	/** 쿼리를 직접 적은 메서드는 이름으로 만들지 않는다. */
	private static boolean isAnnotated(String before) {
		Matcher query = ANNOTATED.matcher(before);
		int annotation = -1;
		while (query.find()) {
			annotation = query.start();
		}
		if (annotation < 0) {
			return false;
		}
		int open = before.indexOf('(', annotation);
		int close = open < 0 ? -1 : JavaText.closing(before, open);
		// 애너테이션 뒤에 다른 메서드의 끝이 없으면 바로 이 메서드의 것이다
		return close > 0 && !before.substring(close).matches("(?s).*(;|\\)\\s*:\\s*[\\w<>?, ]+\\n|}).*");
	}

}
