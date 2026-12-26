package com.querysentinel.diagnose;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;

import com.querysentinel.common.ApiException;
import com.querysentinel.team.TeamDatabases;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

/** 올리는 크기와 개수의 상한을 경계 값으로 확인한다. 압축 폭탄(1GB)은 DiagnosisTests가 본다. */
class ProjectReaderTests {

	private static final int MB = 1024 * 1024;

	@Test
	void uploadsOverFiftyMegabytesAreRejected() throws IOException {
		assertThat(ProjectReader.read("dump.sql", inserts(50 * MB))).hasSize(1);
		assertThatThrownBy(() -> ProjectReader.read("dump.sql", inserts(50 * MB + 1))).isInstanceOf(ApiException.class)
			.hasMessageContaining("50MB까지");
	}

	@Test
	void zipsWithMoreThanFiftyThousandEntriesAreRejected() throws IOException {
		assertThat(read(manyEntries(50_000))).hasSize(1);
		assertThatThrownBy(() -> read(manyEntries(50_001))).isInstanceOf(ApiException.class)
			.hasMessageContaining("파일이 너무 많습니다");
	}

	@Test
	void sourceFilesOverTwoMegabytesAreLeftOut() throws IOException {
		assertThat(read(zip("A.java", filled(2 * MB), "B.java", filled(2 * MB + 1))))
			.extracting(SourceFile::path)
			.containsExactly("A.java");
	}

	@Test
	void allSourceTogetherIsLimitedToFortyMegabytes() throws IOException {
		Object[] full = new Object[40];
		for (int i = 0; i < 20; i++) {
			full[i * 2] = "F" + i + ".java";
			full[i * 2 + 1] = filled(2 * MB);
		}
		assertThat(read(zip(full))).hasSize(20);
		Object[] over = Arrays.copyOf(full, 42);
		over[40] = "Z.java";
		over[41] = filled(1);
		assertThatThrownBy(() -> read(zip(over))).isInstanceOf(ApiException.class)
			.hasMessageContaining("소스가 너무 많습니다");
	}

	@Test
	void sqlThatIsNotDataIsLimitedToFortyMegabytes() {
		byte[] line = ("-- " + "a".repeat(1020) + "\n").getBytes(StandardCharsets.UTF_8);
		ByteArrayOutputStream sql = new ByteArrayOutputStream();
		while (sql.size() <= 40 * MB) {
			sql.writeBytes(line);
		}
		assertThatThrownBy(() -> ProjectReader.read("schema.sql", new ByteArrayInputStream(sql.toByteArray())))
			.isInstanceOf(ApiException.class)
			.hasMessageContaining("SQL 파일이 너무 큽니다");
	}

	@Test
	void rowCountFileLowersProblemsOfSmallTables() throws Exception {
		String schema = """
				CREATE TABLE codes (id BIGINT PRIMARY KEY, label VARCHAR(20), created_at DATETIME);
				CREATE TABLE events (id BIGINT PRIMARY KEY, label VARCHAR(20), created_at DATETIME);
				SELECT id FROM codes WHERE label = ?;
				SELECT id FROM events WHERE label = ?;
				""";
		// 제목 줄, 스키마 이름, 따옴표, 탭 구분, 아직 분석하지 않아 -1인 값이 섞여도 읽는다
		String counts = "table_name,rows\n\"public\".\"Codes\",12\nevents,5000000\nother,-1\n";
		var service = new DiagnosisService(mock(TeamDatabases.class), null, null);
		Report report = service.project(1, "p.zip",
				new ByteArrayInputStream(zip("schema.sql", schema.getBytes(StandardCharsets.UTF_8), "Q.java",
						"class Q { String a = \"SELECT id FROM codes WHERE label = ?\"; String b = \"SELECT id FROM events WHERE label = ?\"; }"
							.getBytes(StandardCharsets.UTF_8),
						"db/rowcounts.csv", counts.getBytes(StandardCharsets.UTF_8))));
		assertThat(report.findings()).filteredOn(finding -> finding.code().equals("MISSING_INDEX"))
			.extracting(Finding::table, finding -> finding.severity().name(), Finding::tableRows)
			.containsExactlyInAnyOrder(tuple("codes", "LOW", 12L), tuple("events", "HIGH", 5_000_000L));
		assertThat(report.notes().toString()).contains("rowcounts.csv", "2개");
	}

	@Test
	void queryStatsFilePutsTheSlowestProblemFirst() throws Exception {
		String schema = """
				CREATE TABLE a (id BIGSERIAL PRIMARY KEY, x INT);
				CREATE TABLE b (id BIGSERIAL PRIMARY KEY, x INT);
				""";
		// 따옴표 안의 쉼표와 줄바꿈, 조회가 아닌 문장, 숫자가 아닌 칸을 견딘다
		String stats = "query,calls,total_ms,rows_sent\n"
				+ "\"SELECT id, x\nFROM public.a WHERE x = $1\",10,50,10\n"
				+ "SELECT id FROM b WHERE x = $1,1000,90000,1000\n"
				+ "UPDATE b SET x = $1,5,999999,5\n"
				+ "SELECT id FROM b WHERE id = $1,many,1,1\n";
		var service = new DiagnosisService(mock(TeamDatabases.class), null, null);
		Report report = service.project(1, "p.zip", new ByteArrayInputStream(
				zip("schema.sql", schema.getBytes(StandardCharsets.UTF_8), "querystats.csv", stats.getBytes(StandardCharsets.UTF_8))));
		assertThat(report.findings()).filteredOn(finding -> finding.code().equals("MISSING_INDEX"))
			.extracting(Finding::table)
			.containsExactly("b", "a");
		assertThat(report.queries()).isEqualTo(2);
		assertThat(report.notes().toString()).contains("querystats.csv의 조회 2개");
	}

	private static List<SourceFile> read(byte[] zip) throws IOException {
		return ProjectReader.read("p.zip", new ByteArrayInputStream(zip));
	}

	/** 정확히 size 바이트인 덤프. 데이터 줄이라 읽고 나면 거의 남지 않는다. */
	private static InputStream inserts(int size) {
		byte[] line = ("INSERT INTO t VALUES ('" + "a".repeat(998) + "');\n").getBytes(StandardCharsets.UTF_8);
		byte[] all = new byte[size];
		for (int at = 0; at < size; at += line.length) {
			System.arraycopy(line, 0, all, at, Math.min(line.length, size - at));
		}
		return new SequenceInputStream(new ByteArrayInputStream(all), InputStream.nullInputStream());
	}

	/** 읽을 파일 하나와 읽지 않는 빈 파일들 */
	private static byte[] manyEntries(int count) throws IOException {
		Object[] entries = new Object[count * 2];
		for (int i = 0; i < count; i++) {
			entries[i * 2] = i == 0 ? "A.java" : "n/" + i + ".txt";
			entries[i * 2 + 1] = new byte[0];
		}
		return zip(entries);
	}

	private static byte[] filled(int size) {
		byte[] bytes = new byte[size];
		Arrays.fill(bytes, (byte) 'a');
		return bytes;
	}

	private static byte[] zip(Object... namesAndContents) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			zip.setLevel(Deflater.BEST_SPEED);
			for (int i = 0; i < namesAndContents.length; i += 2) {
				zip.putNextEntry(new ZipEntry((String) namesAndContents[i]));
				zip.write((byte[]) namesAndContents[i + 1]);
			}
		}
		return bytes.toByteArray();
	}

}
