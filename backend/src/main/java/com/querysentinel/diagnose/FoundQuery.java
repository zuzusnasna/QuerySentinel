package com.querysentinel.diagnose;

import com.querysentinel.common.Engine;
/**
 * 찾아낸 쿼리 하나.
 * @param line 파일의 몇 번째 줄인지. 파일이 아니면 0
 * @param generated 코드가 아니라 메서드 이름 등에서 만든 SQL이면 참. SELECT *는 작성자가 적은 것이 아니다
 * @param stats DB가 기록한 실행 통계. 없으면 null
 */
record FoundQuery(String sql, String source, int line, boolean generated, Stats stats) {

	record Stats(long calls, double avgMs, double totalMs, long avgRowsExamined, long avgRowsSent) {
	}

	/** 도구 안의 표기로 된 SQL. 메서드 이름으로 만든 것은 이미 그 표기다. */
	String readable(Engine engine) {
		return generated ? sql : engine.read(sql);
	}

	static FoundQuery inFile(String sql, SourceFile file, int offset) {
		return new FoundQuery(sql, file.path(), file.lineAt(offset), false, null);
	}

}
