package com.querysentinel.diagnose;

import com.querysentinel.advisor.StaticReview;
import com.querysentinel.common.Engine;
import com.querysentinel.measure.TableInfo;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * DB에 접속하지 않고 크기와 실행 시간을 알 수 있게, 담당자가 DB에서 직접 뽑아 zip에 넣은 파일을 읽는다.
 * 테이블 안의 데이터는 들어 있지 않다.
 */
final class UploadedStats {

	/** 한 줄에 {@code 테이블,행 수} */
	static final String ROW_COUNTS = "rowcounts.csv";

	/** 첫 줄이 {@code query,calls,total_ms}인 CSV. rows_examined, rows_sent 열은 있으면 읽는다 */
	static final String QUERY_STATS = "querystats.csv";

	/** DB를 직접 읽을 때와 같이 시간을 많이 쓴 순서로 이만큼만 본다 */
	private static final int MAX_QUERIES = 200;

	private static final Pattern SELECT = Pattern.compile("^\\s*\\(?\\s*(SELECT|WITH)\\b", Pattern.CASE_INSENSITIVE);

	private static final Pattern SYSTEM = Pattern.compile("\\b(information_schema|performance_schema|pg_\\w+)\\b",
			Pattern.CASE_INSENSITIVE);

	/** PowerShell의 {@code >}는 UTF-16으로 저장하므로 그때 끼는 글자 */
	private static final Pattern ENCODING_NOISE = Pattern.compile("[\\x00\\uFFFD\\uFEFF]");

	private UploadedStats() {
	}

	static boolean isStatsFile(String path) {
		return named(path, ROW_COUNTS) || named(path, QUERY_STATS);
	}

	private static boolean named(String path, String name) {
		return path.substring(path.lastIndexOf('/') + 1).equalsIgnoreCase(name);
	}

	/** 행 수를 테이블 정의에 채운다. 읽지 못한 줄과 모르는 테이블은 건너뛴다. */
	static Map<String, TableInfo> withRowCounts(List<SourceFile> files, Map<String, TableInfo> declared, List<String> notes) {
		if (declared.isEmpty()) {
			return declared;
		}
		List<SourceFile> given = files.stream().filter(file -> named(file.path(), ROW_COUNTS)).toList();
		if (given.isEmpty()) {
			notes.add("행 수를 몰라 작은 테이블의 문제도 심각하게 표시될 수 있습니다. " + ROW_COUNTS + "를 zip에 함께 넣으면 반영합니다.");
			return declared;
		}
		Map<String, Long> counts = new HashMap<>();
		for (SourceFile file : given) {
			for (List<String> cells : rows(file.text())) {
				if (cells.size() == 2 && cells.get(1).matches("\\d{1,18}")) {
					String table = cells.get(0).replace("\"", "");
					counts.put(table.substring(table.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT), Long.parseLong(cells.get(1)));
				}
			}
		}
		Map<String, TableInfo> result = new LinkedHashMap<>();
		int filled = 0;
		for (Map.Entry<String, TableInfo> entry : declared.entrySet()) {
			TableInfo table = entry.getValue();
			Long rows = counts.get(entry.getKey().toLowerCase(Locale.ROOT));
			if (rows != null && table.estimatedRows() == StaticReview.UNKNOWN_ROWS) {
				table = new TableInfo(table.name(), rows, table.columns(), table.indexes(), table.generated(), table.clustered(),
						table.ignoringCase());
				filled++;
			}
			result.put(entry.getKey(), table);
		}
		notes.add(String.format(Locale.ROOT, "%s에서 테이블 %,d개 가운데 %,d개의 행 수를 반영했습니다.%s", ROW_COUNTS, declared.size(), filled,
				filled == 0 ? " 테이블 이름과 형식(한 줄에 테이블,행 수)을 확인하세요." : ""));
		return result;
	}

	/** 실행 통계 파일의 조회. 연결한 DB에서 읽은 것처럼 시간순 정렬에 쓰인다. */
	static List<FoundQuery> queries(List<SourceFile> files, Engine engine, List<String> notes) {
		List<SourceFile> given = files.stream().filter(file -> named(file.path(), QUERY_STATS)).toList();
		if (given.isEmpty()) {
			return List.of();
		}
		List<FoundQuery> found = new ArrayList<>();
		for (SourceFile file : given) {
			List<List<String>> rows = rows(file.text());
			if (rows.isEmpty()) {
				continue;
			}
			List<String> header = rows.getFirst().stream().map(name -> name.strip().toLowerCase(Locale.ROOT)).toList();
			int query = header.indexOf("query");
			int calls = header.indexOf("calls");
			int total = header.indexOf("total_ms");
			if (query < 0 || calls < 0 || total < 0) {
				continue;
			}
			for (List<String> cells : rows.subList(1, rows.size())) {
				if (cells.size() != header.size() || !SELECT.matcher(cells.get(query)).find()
						|| SYSTEM.matcher(cells.get(query)).find()) {
					continue;
				}
				double count = number(cells, calls);
				double ms = number(cells, total);
				if (count >= 1 && ms >= 0) {
					found.add(new FoundQuery(normalize(cells.get(query), engine), "실행 통계", 0, false,
							new FoundQuery.Stats((long) count, ms / count, ms, average(cells, header.indexOf("rows_examined"), count),
									average(cells, header.indexOf("rows_sent"), count))));
				}
			}
		}
		found.sort(Comparator.comparingDouble((FoundQuery query) -> query.stats().totalMs()).reversed());
		notes.add(found.isEmpty()
				? QUERY_STATS + "에서 조회를 읽지 못했습니다. 첫 줄이 query,calls,total_ms인지 확인하세요."
				: String.format(Locale.ROOT, "%s의 조회 %,d개를 실행 시간과 함께 분석했습니다.", QUERY_STATS,
						Math.min(found.size(), MAX_QUERIES)));
		return found.stream().limit(MAX_QUERIES).toList();
	}

	/** MySQL의 DIGEST_TEXT와 pg_stat_statements의 query를 코드에서 찾은 쿼리와 같은 모양으로 맞춘다. */
	private static String normalize(String query, Engine engine) {
		return engine == Engine.POSTGRES ? DigestReader.normalizePostgres(query, "public") : DigestReader.normalize(query, "");
	}

	private static double number(List<String> cells, int column) {
		try {
			return column < 0 ? 0 : Double.parseDouble(cells.get(column).strip());
		}
		catch (NumberFormatException e) {
			return -1;
		}
	}

	private static long average(List<String> cells, int column, double calls) {
		return Math.max(0, (long) (number(cells, column) / calls));
	}

	/** 따옴표로 묶은 칸 안의 구분자와 줄바꿈은 글자다(RFC 4180). 구분자는 첫 줄에 탭이 있으면 탭, 없으면 쉼표 */
	private static List<List<String>> rows(String text) {
		String csv = ENCODING_NOISE.matcher(text).replaceAll("");
		char separator = csv.lines().findFirst().orElse("").indexOf('\t') >= 0 ? '\t' : ',';
		List<List<String>> rows = new ArrayList<>();
		List<String> cells = new ArrayList<>();
		StringBuilder cell = new StringBuilder();
		boolean quoted = false;
		for (int i = 0; i < csv.length(); i++) {
			char c = csv.charAt(i);
			if (quoted) {
				if (c != '"') {
					cell.append(c);
				}
				else if (i + 1 < csv.length() && csv.charAt(i + 1) == '"') {
					cell.append(csv.charAt(++i));
				}
				else {
					quoted = false;
				}
			}
			else if (c == '"' && cell.isEmpty()) {
				quoted = true;
			}
			else if (c == separator) {
				cells.add(cell.toString().strip());
				cell.setLength(0);
			}
			else if (c == '\n') {
				cells.add(cell.toString().strip());
				rows.add(cells);
				cells = new ArrayList<>();
				cell.setLength(0);
			}
			else {
				cell.append(c);
			}
		}
		if (!cell.isEmpty() || !cells.isEmpty()) {
			cells.add(cell.toString().strip());
			rows.add(cells);
		}
		return rows;
	}

}
