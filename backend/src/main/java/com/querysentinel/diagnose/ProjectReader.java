package com.querysentinel.diagnose;

import com.querysentinel.common.ApiException;
import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

/** 올린 zip이나 .sql에서 분석할 파일만 메모리로 읽는다. 디스크에 풀지 않고, 코드를 실행하지도 않는다. */
final class ProjectReader {

	private static final long MAX_UPLOAD = 50L * 1024 * 1024;

	/** 압축을 푼 크기의 상한. 읽지 않고 건너뛰는 파일도 센다 */
	private static final long MAX_INFLATED = 1024L * 1024 * 1024;

	private static final int MAX_FILE = 2 * 1024 * 1024;

	private static final long MAX_TEXT = 40L * 1024 * 1024;

	private static final int MAX_ENTRIES = 50_000;

	private static final Pattern SKIPPED = Pattern.compile(
			"(^|/)(node_modules|\\.git|\\.idea|\\.gradle|build|target|dist|out|vendor|venv|\\.venv|__pycache__|__tests__|tests?|__MACOSX)/");

	private static final Pattern WANTED = Pattern.compile(".*\\.(java|kt|xml|sql|py|js|ts|jsx|tsx|mjs|php|go|rb|cs)$",
			Pattern.CASE_INSENSITIVE);

	private ProjectReader() {
	}

	/** 파일 이름은 Flyway 버전처럼 숫자가 있어도 순서대로 늘어놓는다. 스키마 변경은 순서대로 적용해야 하기 때문이다. */
	static List<SourceFile> read(String name, InputStream upload) throws IOException {
		InputStream limited = new BufferedInputStream(new Limited(upload, MAX_UPLOAD,
				"파일은 50MB까지 올릴 수 있습니다. node_modules나 빌드 결과를 빼고 압축하세요."));
		List<SourceFile> files = name.toLowerCase().endsWith(".sql") ? List.of(new SourceFile(name, sqlWithoutData(limited)))
				: unzip(limited);
		if (files.isEmpty()) {
			throw ApiException.badRequest("읽을 수 있는 소스나 SQL 파일이 없습니다. 프로젝트 폴더를 zip으로 압축했는지 확인하세요.");
		}
		return files.stream().sorted(Comparator.comparing(file -> naturalKey(file.path()))).toList();
	}

	private static List<SourceFile> unzip(InputStream upload) throws IOException {
		List<SourceFile> files = new ArrayList<>();
		long text = 0;
		int entries = 0;
		// 이름의 인코딩이 틀려도 실패하지 않도록 바이트 그대로 받은 뒤 해석한다. Windows에서 만든 zip은 MS949일 수 있다
		try (ZipInputStream zip = new ZipInputStream(upload, StandardCharsets.ISO_8859_1)) {
			Limited inflated = new Limited(zip, MAX_INFLATED, "압축을 풀면 너무 큽니다. 소스 폴더만 압축하세요.");
			for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
				if (++entries > MAX_ENTRIES) {
					throw ApiException.badRequest("파일이 너무 많습니다. 소스 폴더만 압축하세요.");
				}
				String path = decode(entry.getName()).replace('\\', '/');
				if (entry.isDirectory() || SKIPPED.matcher(path).find() || !(WANTED.matcher(path).matches() || UploadedStats.isStatsFile(path))) {
					inflated.transferTo(java.io.OutputStream.nullOutputStream());
					continue;
				}
				String content = path.toLowerCase().endsWith(".sql") ? sqlWithoutData(inflated) : smallText(inflated);
				if (content == null) {
					continue;
				}
				text += content.length();
				if (text > MAX_TEXT) {
					throw ApiException.badRequest("소스가 너무 많습니다. 분석할 모듈만 나눠서 압축하세요.");
				}
				files.add(new SourceFile(path, content));
			}
		}
		catch (ZipException | EOFException e) {
			throw ApiException.badRequest("zip 파일을 읽을 수 없습니다. 끝까지 올라왔는지, 암호를 걸지 않은 zip인지 확인하세요.");
		}
		if (entries == 0) {
			throw ApiException.badRequest("zip 파일이 아니거나 비어 있습니다. .zip이나 .sql 파일을 올리세요.");
		}
		return files;
	}

	/** 사람이 쓴 소스로 보기 어려울 만큼 크면 null */
	private static String smallText(InputStream in) throws IOException {
		ByteArrayOutputStream content = new ByteArrayOutputStream();
		byte[] buffer = new byte[8192];
		for (int count = in.read(buffer); count >= 0; count = in.read(buffer)) {
			if (content.size() <= MAX_FILE) {
				content.write(buffer, 0, count);
			}
		}
		return content.size() > MAX_FILE ? null : content.toString(StandardCharsets.UTF_8);
	}

	/** 덤프의 데이터는 분석하지 않는다. mysqldump는 INSERT 하나를 한 줄에 쓴다. 줄이 아무리 길어도 상한까지만 메모리에 담는다. */
	private static String sqlWithoutData(InputStream in) throws IOException {
		StringBuilder kept = new StringBuilder();
		BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
		StringBuilder line = new StringBuilder();
		int previous = -1;
		int last = -1;
		for (int c = reader.read(); c >= 0; previous = c, c = reader.read()) {
			if (c == '\n' && previous == '\r') {
				continue;
			}
			if (c == '\n' || c == '\r') {
				keep(kept, line, last);
				line.setLength(0);
				last = -1;
				continue;
			}
			last = c;
			if (line.length() <= MAX_TEXT) {
				line.append((char) c);
			}
			// INSERT 줄은 끝이 ;인지 봐야 버릴지 알 수 있어 끝까지 읽는다
			else if (!isInsert(line)) {
				throw tooLargeSql();
			}
		}
		if (!line.isEmpty()) {
			keep(kept, line, last);
		}
		return kept.toString();
	}

	private static void keep(StringBuilder kept, StringBuilder line, int last) {
		kept.append(isInsert(line) && last == ';' ? "" : line).append('\n');
		if (kept.length() > MAX_TEXT) {
			throw tooLargeSql();
		}
	}

	private static boolean isInsert(StringBuilder line) {
		return line.length() >= 7 && line.substring(0, 7).equalsIgnoreCase("INSERT ");
	}

	private static ApiException tooLargeSql() {
		return ApiException.badRequest("SQL 파일이 너무 큽니다. 데이터를 뺀 덤프(mysqldump --no-data)를 올리세요.");
	}

	private static String decode(String name) {
		byte[] bytes = name.getBytes(StandardCharsets.ISO_8859_1);
		if (name.chars().anyMatch(c -> c > 0xff)) {
			return name;
		}
		try {
			return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
		}
		catch (CharacterCodingException e) {
			return new String(bytes, Charset.forName("MS949"));
		}
	}

	private static String naturalKey(String path) {
		return Pattern.compile("\\d+").matcher(path).replaceAll(number -> {
			String digits = number.group();
			return "0".repeat(Math.max(0, 20 - digits.length())) + digits;
		});
	}

	/** 지금까지 읽은 양이 상한을 넘으면 멈춘다. 닫아도 안쪽 스트림은 닫지 않는다. */
	private static class Limited extends FilterInputStream {

		private final String message;

		private long left;

		Limited(InputStream in, long limit, String message) {
			super(in);
			this.left = limit;
			this.message = message;
		}

		@Override
		public int read() throws IOException {
			byte[] one = new byte[1];
			return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
		}

		@Override
		public int read(byte[] buffer, int offset, int length) throws IOException {
			int count = super.read(buffer, offset, length);
			left -= Math.max(count, 0);
			if (left < 0) {
				throw ApiException.badRequest(message);
			}
			return count;
		}

	}

}
