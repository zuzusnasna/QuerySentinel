package com.querysentinel.diagnose;

/** 올린 프로젝트의 파일 하나. path는 압축 파일 안의 경로다. */
record SourceFile(String path, String text) {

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
		return 1 + (int) text.substring(0, Math.min(offset, text.length())).chars().filter(c -> c == '\n').count();
	}

}
