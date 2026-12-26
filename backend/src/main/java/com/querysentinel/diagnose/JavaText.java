package com.querysentinel.diagnose;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;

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

	/**
	 * 위치마다 그 괄호와 짝이 되는 닫는 괄호의 위치. 없으면 -1. 문자열 안의 괄호는 세지 않는다.
	 * 여러 번 찾을 때 쓴다. 닫히지 않은 괄호마다 끝까지 읽으면 입력 길이의 제곱이 걸린다.
	 */
	static int[] closings(String source) {
		int[] closings = new int[source.length()];
		Arrays.fill(closings, -1);
		Deque<Integer> round = new ArrayDeque<>();
		Deque<Integer> curly = new ArrayDeque<>();
		for (int i = 0; i < source.length(); i++) {
			char c = source.charAt(i);
			if (c == '"' || c == '\'') {
				i = stringEnd(source, i) - 1;
			}
			else if (c == '(' || c == '{') {
				(c == '(' ? round : curly).push(i);
			}
			else if (c == ')' || c == '}') {
				Integer open = (c == ')' ? round : curly).poll();
				if (open != null) {
					closings[open] = i;
				}
			}
		}
		return closings;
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
