package com.querysentinel.diagnose;

import java.util.Arrays;
import java.util.stream.IntStream;

/** 올린 프로젝트의 파일 하나. path는 압축 파일 안의 경로다. */
record SourceFile(String path, String text, int[] lineBreaks) {

	SourceFile(String path, String text) {
		this(path, text, IntStream.range(0, text.length()).filter(i -> text.charAt(i) == '\n').toArray());
	}

	boolean hasExtension(String... extensions) {
		String lower = path.toLowerCase(java.util.Locale.ROOT);
		for (String extension : extensions) {
			if (lower.endsWith("." + extension)) {
				return true;
			}
		}
		return false;
	}

	int lineAt(int offset) {
		int found = Arrays.binarySearch(lineBreaks, offset);
		return 1 + (found >= 0 ? found : -found - 1);
	}

}
