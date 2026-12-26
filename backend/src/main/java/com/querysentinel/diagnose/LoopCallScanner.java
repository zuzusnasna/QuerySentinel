package com.querysentinel.diagnose;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 반복문 안에서 한 건씩 조회하는 코드(N+1)를 찾는다. 쿼리 하나하나는 빨라도 횟수만큼 왕복한다. */
final class LoopCallScanner {

	private static final Pattern LOOP = Pattern.compile("\\b(?:for|while)\\s*\\(|\\.forEach\\s*([({])");

	private static final Pattern CALL = Pattern.compile(
			"\\b(?!(?:object|model|json|row|bean)Mapper\\b)\\w*(?:[rR]epository|[mM]apper|[dD]ao|DAO)\\s*\\.\\s*(?:find|get|select|count|exists)\\w*\\s*\\([^;\\n]*");

	private LoopCallScanner() {
	}

	static List<FoundQuery> scan(List<SourceFile> files) {
		List<FoundQuery> found = new ArrayList<>();
		for (SourceFile file : files) {
			if (!file.hasExtension("java", "kt")) {
				continue;
			}
			String text = JavaText.withoutComments(file.text());
			int[] closings = JavaText.closings(text);
			Matcher loop = LOOP.matcher(text);
			int covered = 0;
			int semicolon = -1;
			while (loop.find()) {
				int open = loop.end() - 1;
				int close = closings[open];
				if (close < 0) {
					continue;
				}
				int[] body;
				if (loop.group(1) != null) {
					body = new int[] { open, close };
				}
				else {
					// for (... : repository.findAll())의 괄호 안은 한 번만 실행된다
					int start = close + 1;
					while (start < text.length() && Character.isWhitespace(text.charAt(start))) {
						start++;
					}
					boolean block = start < text.length() && text.charAt(start) == '{';
					if (!block && semicolon < start) {
						int next = text.indexOf(';', start);
						semicolon = next < 0 ? text.length() : next;
					}
					int end = block ? closings[start] : semicolon < text.length() ? semicolon : -1;
					body = end < 0 ? null : new int[] { start, end };
				}
				if (body == null || body[1] <= covered) {
					continue;
				}
				Matcher call = CALL.matcher(text).region(Math.max(body[0], covered), body[1]);
				while (call.find()) {
					found.add(new FoundQuery(call.group().strip(), file.path(), file.lineAt(call.start()), false, null));
				}
				covered = body[1];
			}
		}
		return found;
	}

}
