package com.querysentinel.diagnose;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 소스 코드의 문자열에서 SELECT 문을 찾는다. {@code +}로 이어 붙인 문자열은 하나로 합친다. */
final class LiteralSqlScanner {

	/** @param offset 파일에서 시작하는 위치. @param partial 뒤에 다른 조각을 덧붙이는 문자열이라 이것만으로는 판단할 수 없는지 */
	record Literal(String text, int offset, boolean partial) {
	}

	/** 화면에 보여 줄 문장("Select an item from the list")과 구분하려고 키워드의 대소문자가 섞인 것은 뺀다. */
	private static final Pattern SQL = Pattern.compile(
			"\\s*+(?:\\(\\s*+)?(?:(?:SELECT|select)\\s.*\\b(?:FROM|from|From)\\s.*|(?:WITH|with)\\s.*\\b(?:SELECT|select)\\s.*|(?:FROM|from)\\s+[A-Z]\\w+.*)",
			Pattern.DOTALL);

	private static final Pattern ASSIGNED = Pattern.compile("(\\w+)\\s*(?::\\s*\\w+\\s*)?=\\s*[$@frFR]*$");

	/** 뒤에 덧붙이는 변수. 문자열마다 파일 전체를 다시 찾지 않도록 한 번에 모은다 */
	private static final Pattern APPENDED = Pattern.compile("\\b(\\w++)\\s*+(?:\\+=|\\.=|=\\s*+\\$?+\\1\\s*+[+.])");

	private static final int LOOK_BEHIND = 80;

	private final SourceFile file;

	private final String text;

	private final boolean hashComment;

	private final boolean singleQuoted;

	private final boolean multiline;

	private final char join;

	private final List<Literal> found = new ArrayList<>();

	private Set<String> appended;

	private LiteralSqlScanner(SourceFile file) {
		this.file = file;
		this.text = file.text();
		this.hashComment = file.hasExtension("py", "rb", "php");
		this.singleQuoted = !file.hasExtension("java", "kt", "go", "cs");
		this.multiline = file.hasExtension("php", "rb");
		this.join = file.hasExtension("php") ? '.' : '+';
	}

	static List<Literal> scan(SourceFile file) {
		LiteralSqlScanner scanner = new LiteralSqlScanner(file);
		scanner.scan();
		return scanner.found;
	}

	static boolean isSql(String text) {
		return SQL.matcher(text).matches();
	}

	private void scan() {
		int i = 0;
		while (i < text.length()) {
			int comment = commentEnd(i);
			if (comment > i) {
				i = comment;
			}
			else if (isQuote(i)) {
				i = concatenated(i);
			}
			else if (text.charAt(i) == '\'') {
				// 문자 하나('"')를 문자열의 시작으로 오해하지 않는다
				i = quoteEnd(i);
			}
			else {
				i++;
			}
		}
	}

	/** 이어 붙인 문자열을 끝까지 읽고 다음 위치를 돌려준다. */
	private int concatenated(int start) {
		StringBuilder joined = new StringBuilder();
		int i = start;
		int end;
		while (true) {
			end = quoteEnd(i);
			joined.append(content(i, end));
			int next = skipBlank(end);
			if (next < text.length() && isQuote(next) && file.hasExtension("py", "rb")) {
				i = next;
				continue;
			}
			if (next >= text.length() || text.charAt(next) != join || text.startsWith("+=", next)) {
				break;
			}
			next = skipBlank(next + 1);
			if (next < text.length() && !isQuote(next)) {
				// 사이에 낀 변수는 값 하나로 본다
				joined.append('?');
				next = skipBlank(expressionEnd(next));
				if (next >= text.length() || text.charAt(next) != join) {
					end = next;
					break;
				}
				next = skipBlank(next + 1);
			}
			if (next >= text.length() || !isQuote(next)) {
				end = next;
				break;
			}
			i = next;
		}
		if (isSql(joined.toString()) || joined.toString().stripLeading().startsWith("<script>")) {
			found.add(new Literal(joined.toString(), start, isPartial(start)));
		}
		return Math.max(end, start + 1);
	}

	private boolean isPartial(int start) {
		String before = text.substring(Math.max(0, start - LOOK_BEHIND), start);
		if (before.stripTrailing().endsWith("append(") || before.stripTrailing().endsWith("StringBuilder(")) {
			return true;
		}
		var assigned = ASSIGNED.matcher(before);
		return assigned.find() && appended().contains(assigned.group(1));
	}

	private Set<String> appended() {
		if (appended == null) {
			appended = APPENDED.matcher(text).results().map(found -> found.group(1)).collect(Collectors.toSet());
		}
		return appended;
	}

	private int expressionEnd(int from) {
		int depth = 0;
		for (int i = from; i < text.length(); i++) {
			char c = text.charAt(i);
			if (isQuote(i)) {
				i = quoteEnd(i) - 1;
			}
			else if (c == '(' || c == '[' || c == '{') {
				depth++;
			}
			else if ((c == ')' || c == ']' || c == '}') && --depth < 0) {
				return i;
			}
			else if (depth == 0 && (c == ';' || c == ',' || c == join && join == '+')) {
				return i;
			}
			else if (depth == 0 && c == join && i > from && Character.isWhitespace(text.charAt(i - 1))) {
				return i;
			}
		}
		return text.length();
	}

	private boolean isQuote(int i) {
		char c = text.charAt(i);
		return c == '"' || c == '\'' && singleQuoted || c == '`' && file.hasExtension("js", "ts", "jsx", "tsx", "mjs", "go");
	}

	private int quoteEnd(int start) {
		String triple = text.startsWith("\"\"\"", start) ? "\"\"\"" : text.startsWith("'''", start) ? "'''" : null;
		if (triple != null && file.hasExtension("java", "kt", "py", "cs")) {
			int end = text.indexOf(triple, start + 3);
			return end < 0 ? text.length() : end + 3;
		}
		char quote = text.charAt(start);
		for (int i = start + 1; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '\\') {
				i++;
			}
			else if (c == quote) {
				return i + 1;
			}
			else if (c == '\n' && quote != '`' && !multiline && !(start > 0 && text.charAt(start - 1) == '@')) {
				return i;
			}
			else if (c == '$' && quote == '`' && text.startsWith("${", i)) {
				int close = SqlScript.closing(text.substring(i, Math.min(text.length(), i + 500)).replace('{', '(').replace('}', ')'), 1);
				i += Math.max(close, 0);
			}
		}
		return text.length();
	}

	private String content(int start, int end) {
		int quotes = text.startsWith("\"\"\"", start) || text.startsWith("'''", start) ? 3 : 1;
		if (end - start < quotes * 2) {
			return "";
		}
		String raw = text.substring(start + quotes, end - quotes);
		StringBuilder plain = new StringBuilder();
		for (int i = 0; i < raw.length(); i++) {
			char c = raw.charAt(i);
			if (c == '\\' && i + 1 < raw.length()) {
				char escaped = raw.charAt(++i);
				plain.append(switch (escaped) {
					case 'n', 'r', 't', '\n', '\r' -> " ";
					case '\'' -> "'";
					case '"' -> "\"";
					default -> "\\" + escaped;
				});
			}
			else {
				plain.append(c);
			}
		}
		return plain.toString();
	}

	private int skipBlank(int from) {
		int i = from;
		while (i < text.length()) {
			int comment = commentEnd(i);
			if (comment > i) {
				i = comment;
			}
			else if (Character.isWhitespace(text.charAt(i))) {
				i++;
			}
			else {
				break;
			}
		}
		return i;
	}

	private int commentEnd(int i) {
		boolean python = file.hasExtension("py", "rb");
		if (!python && text.startsWith("/*", i)) {
			int end = text.indexOf("*/", i + 2);
			return end < 0 ? text.length() : end + 2;
		}
		if (hashComment && text.charAt(i) == '#' || !python && text.startsWith("//", i)) {
			int end = text.indexOf('\n', i);
			return end < 0 ? text.length() : end;
		}
		return i;
	}

}
