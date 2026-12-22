package com.querysentinel.diagnose;

/** Java·Kotlin 소스를 정규식으로 읽을 때 문자열과 주석을 건너뛴다. */
final class JavaText {

	private JavaText() {
	}

	/** 주석을 같은 길이의 공백으로 지운다. 위치와 줄 번호가 유지된다. */
	static String withoutComments(String source) {
		StringBuilder plain = new StringBuilder(source);
		for (int i = 0; i < source.length(); i++) {
			char c = source.charAt(i);
			if (c == '"' || c == '\'') {
				i = stringEnd(source, i) - 1;
			}
			else if (source.startsWith("//", i) || source.startsWith("/*", i)) {
				int end = source.indexOf(source.charAt(i + 1) == '/' ? "\n" : "*/", i + 2);
				end = end < 0 ? source.length() : source.charAt(i + 1) == '/' ? end : end + 2;
				for (int at = i; at < end; at++) {
					if (source.charAt(at) != '\n') {
						plain.setCharAt(at, ' ');
					}
				}
				i = end - 1;
			}
		}
		return plain.toString();
	}

	/** 여는 괄호와 짝이 되는 닫는 괄호의 위치. 없으면 -1 */
	static int closing(String source, int open) {
		char opening = source.charAt(open);
		char closing = opening == '(' ? ')' : opening == '{' ? '}' : '>';
		int depth = 0;
		for (int i = open; i < source.length(); i++) {
			char c = source.charAt(i);
			if (c == '"' || c == '\'') {
				i = stringEnd(source, i) - 1;
			}
			else if (c == opening) {
				depth++;
			}
			else if (c == closing && --depth == 0) {
				return i;
			}
		}
		return -1;
	}

	private static int stringEnd(String source, int start) {
		if (source.startsWith("\"\"\"", start)) {
			int end = source.indexOf("\"\"\"", start + 3);
			return end < 0 ? source.length() : end + 3;
		}
		for (int i = start + 1; i < source.length(); i++) {
			char c = source.charAt(i);
			if (c == '\\') {
				i++;
			}
			else if (c == source.charAt(start) || c == '\n') {
				return i + 1;
			}
		}
		return source.length();
	}

}
