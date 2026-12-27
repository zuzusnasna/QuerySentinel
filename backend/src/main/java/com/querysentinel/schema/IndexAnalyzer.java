package com.querysentinel.schema;

import com.querysentinel.common.Engine;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.TableInfo;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** DB가 모아 둔 인덱스 사용 통계로 쓰이지 않는 인덱스와 하나로 합칠 수 있는 인덱스를 찾는다. 대상 DB를 바꾸지 않는다. */
public final class IndexAnalyzer {

	/** 통계를 모은 지 이보다 짧으면 주 단위 작업이 아직 안 돌았을 수 있다 */
	private static final Duration RECENT = Duration.ofDays(7);

	private static final int MAX_MERGED_COLUMNS = 5;

	/** SELECT 권한이 없을 때의 MySQL 오류 번호 */
	private static final int DENIED = 1142;

	/** 통계를 읽을 때 화면에 함께 보일 한계 */
	public static final String CAUTION = "사용 통계는 지금 연결한 서버 하나의 것입니다. 복제본에서만 쓰는 인덱스는 쓰이지 않는 것처럼 보이므로 복제본의 통계도 확인하세요. "
			+ "통계를 초기화했거나 서버를 다시 시작한 직후의 결과는 믿지 말고, 월말 배치처럼 가끔 도는 쿼리도 확인한 뒤 지우세요.";

	/**
	 * @param unavailable 통계로 판단하지 못한 이유. 판단했으면 null
	 * @param since 통계를 모으기 시작한 때. 알 수 없으면 null
	 * @param recent since를 알 수 없거나 얼마 지나지 않아 결과를 믿기 어려우면 참
	 */
	public record Analysis(String unavailable, Instant since, boolean recent, List<Unused> unused, List<Merge> merges) {
	}

	public record Unused(String table, String name, List<String> columns) {
	}

	/** first의 컬럼 뒤에 second에만 있는 컬럼을 붙인 columns 하나로 둘을 대신할 수 있는 후보. reads는 읽은 횟수 */
	public record Merge(String table, Used first, Used second, List<String> columns) {
	}

	public record Used(String name, List<String> columns, long reads) {
	}

	/** kept는 제약을 받치거나 다시 만들면 잃는 것이 있어 건드리면 안 되는 인덱스 */
	private record Stat(long reads, boolean kept) {
	}

	private record Stats(String unavailable, Instant since, Map<String, Stat> indexes) {
	}

	private IndexAnalyzer() {
	}

	public static Analysis analyze(Connection connection, String schema, Collection<TableInfo> tables) throws SQLException {
		if (Engine.of(connection).isIndexOnly()) {
			return new Analysis(Engine.of(connection).label() + "의 인덱스 사용 통계는 아직 읽지 않습니다.", null, true, List.of(), List.of());
		}
		Stats stats = Engine.of(connection) == Engine.POSTGRES ? postgres(connection, schema) : mysql(connection, schema);
		boolean recent = stats.since() == null || stats.since().isAfter(Instant.now().minus(RECENT));
		if (stats.unavailable() != null) {
			return new Analysis(stats.unavailable(), stats.since(), recent, List.of(), List.of());
		}
		List<Unused> unused = new ArrayList<>();
		List<Merge> merges = new ArrayList<>();
		for (TableInfo table : tables) {
			Set<String> redundant = RedundantIndexFinder.find(table).stream().map(each -> each.index().name()).collect(Collectors.toSet());
			List<Used> mergeable = new ArrayList<>();
			for (IndexInfo index : table.indexes()) {
				Stat stat = stats.indexes().get(key(table.name(), index.name()));
				// 통계에 없는 인덱스는 판단하지 않는다
				if (stat == null || stat.kept() || index.unique() || index.name().equals("PRIMARY") || redundant.contains(index.name())) {
					continue;
				}
				if (stat.reads() == 0) {
					unused.add(new Unused(table.name(), index.name(), index.columns()));
				}
				else if (!index.isPartial() && index.columns().stream().noneMatch(column -> column.contains("(") || column.contains(" "))) {
					mergeable.add(new Used(index.name(), index.columns(), stat.reads()));
				}
			}
			merge(table.name(), mergeable, merges);
		}
		return new Analysis(null, stats.since(), recent, unused, merges);
	}

	/** 첫 컬럼이 같은 둘을 짝짓는다. 많이 읽는 인덱스의 컬럼 순서를 지키고, 한 인덱스는 한 번만 쓴다. */
	private static void merge(String table, List<Used> indexes, List<Merge> found) {
		List<Used> left = new ArrayList<>(indexes);
		left.sort(Comparator.comparingLong(Used::reads).reversed());
		while (!left.isEmpty()) {
			Used first = left.removeFirst();
			for (Used second : left) {
				Set<String> columns = new LinkedHashSet<>(first.columns());
				columns.addAll(second.columns());
				if (first.columns().getFirst().equals(second.columns().getFirst()) && columns.size() <= MAX_MERGED_COLUMNS) {
					found.add(new Merge(table, first, second, List.copyOf(columns)));
					left.remove(second);
					break;
				}
			}
		}
	}

	private static String key(String table, String index) {
		return table.toLowerCase(Locale.ROOT) + "." + index;
	}

	private static Stats mysql(Connection connection, String schema) throws SQLException {
		Instant since = null;
		Map<String, Stat> indexes = new HashMap<>();
		long reads = 0;
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SHOW GLOBAL STATUS LIKE 'Uptime'")) {
			if (rs.next()) {
				since = Instant.now().minusSeconds(rs.getLong(2));
			}
		}
		// MySQL은 외래 키 검사를 인덱스 사용으로 세지 않는다
		Set<String> foreign = foreignKeyIndexes(connection, schema);
		try (PreparedStatement statement = connection.prepareStatement("SELECT OBJECT_NAME, INDEX_NAME, COUNT_READ "
				+ "FROM performance_schema.table_io_waits_summary_by_index_usage WHERE OBJECT_TYPE = 'TABLE' AND OBJECT_SCHEMA = ?")) {
			statement.setString(1, schema);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					reads += rs.getLong(3);
					// INDEX_NAME이 NULL인 줄은 인덱스 없이 읽은 횟수다
					if (rs.getString(2) != null) {
						String key = key(rs.getString(1), rs.getString(2));
						indexes.put(key, new Stat(rs.getLong(3), foreign.contains(key)));
					}
				}
			}
		}
		catch (SQLException e) {
			if (e.getErrorCode() != DENIED) {
				throw e;
			}
			return new Stats("인덱스 사용 통계를 읽을 권한이 없어 미사용·통합 후보를 판단하지 못했습니다. DB 관리자가 대상 계정에 "
					+ "GRANT SELECT ON performance_schema.table_io_waits_summary_by_index_usage를 주어야 합니다.", since, Map.of());
		}
		return new Stats(reads == 0 ? "DB에 기록된 조회가 없어 판단하지 않았습니다. 서버를 막 다시 시작했거나 performance_schema가 꺼져 있을 수 있습니다." : null,
				since, indexes);
	}

	/** 외래 키 컬럼으로 시작하는 인덱스의 {@link #key} */
	private static Set<String> foreignKeyIndexes(Connection connection, String schema) throws SQLException {
		Set<String> found = new HashSet<>();
		String sql = """
				SELECT DISTINCT s.TABLE_NAME, s.INDEX_NAME
				FROM information_schema.KEY_COLUMN_USAGE k
				JOIN information_schema.STATISTICS s ON s.TABLE_SCHEMA = k.TABLE_SCHEMA AND s.TABLE_NAME = k.TABLE_NAME
				  AND s.COLUMN_NAME = k.COLUMN_NAME AND s.SEQ_IN_INDEX = k.ORDINAL_POSITION
				WHERE k.TABLE_SCHEMA = ? AND k.REFERENCED_TABLE_NAME IS NOT NULL""";
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1, schema);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					found.add(key(rs.getString(1), rs.getString(2)));
				}
			}
		}
		return found;
	}

	private static Stats postgres(Connection connection, String schema) throws SQLException {
		Instant since;
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT current_setting('track_counts'), stats_reset "
						+ "FROM pg_stat_database WHERE datname = current_database()")) {
			rs.next();
			since = rs.getTimestamp(2) == null ? null : rs.getTimestamp(2).toInstant();
			if (rs.getString(1).equals("off")) {
				return new Stats("track_counts가 꺼져 있어 인덱스 사용 통계가 쌓이지 않습니다. DB 관리자가 켜야 판단할 수 있습니다.", since, Map.of());
			}
		}
		// 제약을 받치는 인덱스와, 합치면 잃는 INCLUDE 컬럼이나 연산자 클래스가 있는 인덱스는 kept
		String sql = """
				SELECT s.relname, CASE WHEN i.indisprimary THEN 'PRIMARY' ELSE s.indexrelname END, s.idx_scan,
				  i.indisunique OR i.indisexclusion OR i.indisreplident OR i.indnatts > i.indnkeyatts
				    OR EXISTS (SELECT 1 FROM pg_opclass o WHERE o.oid = ANY (i.indclass) AND NOT o.opcdefault),
				  t.seq_scan
				FROM pg_stat_user_indexes s
				JOIN pg_index i ON i.indexrelid = s.indexrelid
				JOIN pg_stat_user_tables t ON t.relid = s.relid
				WHERE s.schemaname = ?""";
		Map<String, Stat> indexes = new HashMap<>();
		long reads = 0;
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setString(1, schema);
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					reads += rs.getLong(3) + rs.getLong(5);
					indexes.put(key(rs.getString(1), rs.getString(2)), new Stat(rs.getLong(3), rs.getBoolean(4)));
				}
			}
		}
		return new Stats(reads == 0 ? "DB에 기록된 조회가 없어 판단하지 않았습니다. 통계를 막 초기화했을 수 있습니다." : null, since, indexes);
	}

}
