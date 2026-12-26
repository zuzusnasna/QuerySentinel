package com.querysentinel.diagnose;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.Engine;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** 올린 파일이 악의적으로 길어도 분석이 메모리나 시간을 다 쓰지 않는지 본다. */
class UploadParserLimitTests {

	private static final String ENTITY = "import jakarta.persistence.Entity;\n@Entity class Order { @Id Long id; String state; }\n";

	@Test
	void stopsReadingASqlLineWithoutNewlineAtTheTextLimit() throws IOException {
		byte[] zip = zipOfOneLine("SELECT ", 400);
		ByteArrayInputStream upload = new ByteArrayInputStream(zip);

		assertThatThrownBy(() -> ProjectReader.read("a.zip", upload)).isInstanceOf(ApiException.class)
			.hasMessageContaining("SQL 파일이 너무 큽니다");
		assertThat(upload.available()).as("읽지 않고 남긴 압축 바이트").isGreaterThan(zip.length / 2);
	}

	/** mysqldump의 긴 INSERT 한 줄은 상한을 넘어도 데이터라서 버린다. */
	@Test
	void dropsAnInsertLineLongerThanTheTextLimit() throws IOException {
		byte[] zip = zipOfOneLine("INSERT INTO t VALUES ", 50);

		List<SourceFile> files = ProjectReader.read("a.zip", new ByteArrayInputStream(zip));

		assertThat(files).singleElement().extracting(SourceFile::text).isEqualTo("\nSELECT 1;\n");
	}

	/** head 뒤에 메가바이트 단위의 'a'를 붙여 세미콜론으로 끝낸 한 줄과, 그다음 줄의 SELECT */
	private static byte[] zipOfOneLine(String head, int megabytes) throws IOException {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			zip.putNextEntry(new ZipEntry("dump.sql"));
			zip.write(head.getBytes(StandardCharsets.UTF_8));
			byte[] chunk = new byte[1024 * 1024];
			Arrays.fill(chunk, (byte) 'a');
			for (int i = 0; i < megabytes; i++) {
				zip.write(chunk);
			}
			zip.write(";\r\nSELECT 1;\r\n".getBytes(StandardCharsets.UTF_8));
		}
		return bytes.toByteArray();
	}

	private static final String ENTITY_HEAD = "import jakarta.persistence.Entity;\n@Entity ";

	static Stream<Arguments> longInputs() {
		return Stream.of(
				source("공백이 긴 문자열", "A.java", "String s = \"" + " ".repeat(1_000_000) + "x\";"),
				source("닫지 않은 ${", "a.sql", "SELECT " + "${".repeat(300_000) + ";"),
				source("닫지 않은 #{", "a.sql", "SELECT " + "#{".repeat(300_000) + ";"),
				source("점이 긴 JPQL", "A.java", ENTITY
						+ "interface R { @Query(\"SELECT o FROM Order o WHERE " + "a.".repeat(100_000) + "B = 1\") void q(); }"),
				source("인덱스 컬럼의 긴 공백", "a.sql", "CREATE TABLE t (a int, KEY k (a" + " ".repeat(1_000_000) + "x));"),
				source("닫지 않은 DOCTYPE", "a.xml", "<mapper>" + "<!DOCTYPE".repeat(200_000)),
				source("본문 없는 interface", "A.java", ENTITY + "interface a ".repeat(100_000)),
				source("By가 긴 메서드 이름", "A.java", ENTITY + "interface OrderRepository extends JpaRepository<Order, Long> { void find"
						+ "ByA".repeat(100_000) + "; }"),
				source("ALTER의 긴 공백", "a.sql",
						"CREATE TABLE t (a int);\nALTER TABLE t DROP COLUMN a" + " ".repeat(1_000_000) + "x;"),
				source("MySQL이 긴 낱말", "A.java", "// " + "MySQL".repeat(300_000)),
				source("이어 붙이는 SQL 변수", "A.java", "String q = \"SELECT a FROM t\";\n".repeat(30_000)),
				source("Kotlin 필드의 긴 공백", "A.kt", ENTITY_HEAD + "class T(val id: A" + " ".repeat(300_000) + "!)"),
				source("반복한 제어자", "A.java", ENTITY_HEAD + "class T { " + "final ".repeat(100_000) + "; }"),
				source("줄이 많은 필드 선언", "A.java", ENTITY_HEAD + "class T { int a" + "\n".repeat(200_000) + "; }"),
				source("메서드가 많은 repository", "A.java", ENTITY + "interface OrderRepository extends JpaRepository<Order, Long> {\n"
						+ "List<Order> findByState(String s);\n".repeat(30_000) + "}"),
				source("select가 많은 매퍼", "a.xml", "<mapper namespace=\"m\">" + IntStream.range(0, 30_000)
						.mapToObj(i -> "<select id=\"q" + i + "\">SELECT a FROM t</select>")
						.collect(Collectors.joining()) + "</mapper>"),
				source("prefixOverrides의 긴 공백", "a.xml", "<mapper namespace=\"m\"><select id=\"q\">SELECT a FROM t <trim prefixOverrides=\"a"
						+ " ".repeat(1_000_000) + "b\">x</trim></select></mapper>"),
				source("별칭 뒤의 긴 경로", "A.java", ENTITY
						+ "interface R { @Query(\"SELECT o FROM Order o WHERE o." + "a.".repeat(100_000) + "B = 1\") void q(); }"),
				source("닫지 않은 for", "A.java", "for (".repeat(300_000)),
				source("닫지 않은 @Query", "A.java", "@Query( String a = \"SELECT a FROM t\";\n".repeat(20_000)),
				source("닫지 않은 파생 메서드", "A.java",
						ENTITY + "interface OrderRepository extends JpaRepository<Order, Long> {" + "void findByState(\n".repeat(50_000) + "}"),
				source("본문이 없는 for", "A.java", "for () ".repeat(300_000) + ";"),
				source("닫지 않은 엔티티", "A.java", "import jakarta.persistence.Entity;\n" + "@Entity class A {\n".repeat(50_000)),
				source("두 번씩 겹친 include", "a.xml", "<mapper namespace=\"m\">" + IntStream.range(0, 29)
						.mapToObj(i -> "<sql id=\"s" + i + "\"><include refid=\"s" + (i + 1) + "\"/><include refid=\"s" + (i + 1) + "\"/></sql>")
						.collect(Collectors.joining()) + "<sql id=\"s29\">a,</sql><select id=\"q\">SELECT <include refid=\"s0\"/> a FROM t</select></mapper>"),
				source("큰 조각을 여러 select가 include", "a.xml", "<mapper namespace=\"m\"><sql id=\"s\">" + "a,".repeat(200_000) + "</sql>"
						+ IntStream.range(0, 2_000).mapToObj(i -> "<select id=\"q" + i + "\">SELECT <include refid=\"s\"/> a FROM t</select>")
							.collect(Collectors.joining()) + "</mapper>"));
	}

	private static Arguments source(String name, String path, String text) {
		return Arguments.of(name, new SourceFile(path, text));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("longInputs")
	void analyzesLongInputQuickly(String name, SourceFile file) {
		assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertThatCode(() -> analyze(file)).doesNotThrowAnyException());
	}

	private static void analyze(SourceFile file) {
		List<SourceFile> files = List.of(file);
		JpaModel model = new JpaModel(files);
		new ProjectQueries(files, model);
		DiagnosisService.engineOf(files);
		model.tables();
		if (file.hasExtension("sql")) {
			for (Engine engine : Engine.values()) {
				SchemaScript schema = new SchemaScript(engine);
				SqlScript.split(file.text()).forEach(statement -> schema.apply(statement.sql()));
			}
		}
		LoopCallScanner.scan(files);
	}

}
