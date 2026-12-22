package com.querysentinel.slowlog;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** MySQL 슬로우 쿼리 로그를 한 건씩 읽는다. 파일 전체를 메모리에 올리지 않는다. */
final class SlowLogReader {

	/** @param schema 로그에 나오지 않았으면 null. @param sql 너무 길면 null */
	record Entry(String schema, double ms, long rowsExamined, String sql) {
	}

	/** 등록할 수 있는 쿼리 길이와 같다. */
	private static final int MAX_SQL = 20_000;

	private static final Pattern STATS = Pattern
		.compile("^# Query_time: (\\d+(?:\\.\\d+)?)\\s.*?Rows_examined: (\\d{1,18})(?!\\d).*");

	/** 스키마가 바뀔 때만 적히므로 다음 건에도 이어진다. */
	private static final Pattern USE = Pattern.compile("^use `?([^`;]+)`?;$", Pattern.CASE_INSENSITIVE);

	private static final Pattern TIMESTAMP = Pattern.compile("^SET timestamp=\\d+;$");

	private final Consumer<Entry> entries;

	private String schema;

	/** 아직 통계 줄을 만나지 않았으면 null */
	private Matcher stats;

	private final StringBuilder sql = new StringBuilder();

	private SlowLogReader(Consumer<Entry> entries) {
		this.entries = entries;
	}

	static void read(BufferedReader log, Consumer<Entry> entries) throws IOException {
		SlowLogReader reader = new SlowLogReader(entries);
		for (String line = log.readLine(); line != null; line = log.readLine()) {
			reader.accept(line);
		}
		reader.finish();
	}

	private void accept(String line) {
		if (line.startsWith("# Time: ") || line.startsWith("# User@Host: ")) {
			finish();
			return;
		}
		if (line.startsWith("# Query_time: ")) {
			finish();
			Matcher matcher = STATS.matcher(line);
			stats = matcher.matches() ? matcher : null;
			return;
		}
		if (stats == null) {
			return;
		}
		if (sql.isEmpty()) {
			Matcher use = USE.matcher(line);
			if (use.matches()) {
				schema = use.group(1);
				return;
			}
			if (line.startsWith("#") || TIMESTAMP.matcher(line).matches()) {
				return;
			}
		}
		if (sql.length() <= MAX_SQL) {
			sql.append(line, 0, Math.min(line.length(), MAX_SQL + 1)).append('\n');
		}
	}

	private void finish() {
		if (stats != null && !sql.isEmpty()) {
			entries.accept(new Entry(schema, Double.parseDouble(stats.group(1)) * 1000, Long.parseLong(stats.group(2)),
					sql.length() > MAX_SQL ? null : sql.toString()));
		}
		stats = null;
		sql.setLength(0);
	}

}
