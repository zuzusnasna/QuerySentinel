package com.querysentinel.slowlog;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.Engine;
import com.querysentinel.common.InvalidSqlException;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.query.SelectParser;
import com.querysentinel.query.SqlText;
import com.querysentinel.slowlog.QueryShape.Param;
import com.querysentinel.team.TeamDatabases;
import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/** 슬로우 쿼리 로그를 비슷한 쿼리끼리 묶어, 전체 시간을 많이 쓴 순서로 보여준다. 로그는 저장하지 않는다. */
@Service
class SlowLogService {

	/** @param notSelect SELECT가 아니어서 뺀 건수. @param unsupported 감시할 수 없는 SELECT라 뺀 건수. @param truncated 종류가 너무 많아 일부를 뺐는지 */
	record Result(int read, int notSelect, int unsupported, boolean truncated, List<Group> groups) {
	}

	/** @param params 가장 느렸던 실행의 값. @param otherSchema 팀이 감시하는 스키마가 아니라 등록할 수 없는지 */
	record Group(String sql, List<Param> params, String schema, boolean otherSchema, Long registeredId,
			String registeredName, int count, double totalMs, double avgMs, double maxMs, long avgRows) {
	}

	private static final long MAX_BYTES = 50L * 1024 * 1024;

	private static final int MAX_GROUPS = 50;

	private static final int MAX_SHAPES = 5000;

	private static final Pattern SELECT = Pattern.compile("^[(\\s]*(SELECT|WITH)\\b.*", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

	private final QueryService queries;

	private final TeamDatabases databases;

	/** 큰 파일을 여럿 함께 읽으면 메모리와 CPU를 많이 쓰므로 하나씩 읽는다. */
	private final Semaphore reading = new Semaphore(1);

	SlowLogService(QueryService queries, TeamDatabases databases) {
		this.queries = queries;
		this.databases = databases;
	}

	Result read(long teamId, InputStream log) throws IOException {
		if (databases.engine(teamId) == Engine.POSTGRES) {
			throw ApiException.badRequest("PostgreSQL 로그는 아직 읽지 못합니다. 진단 화면에서 연결된 DB를 진단하면 pg_stat_statements의 통계로 느린 쿼리를 찾습니다.");
		}
		if (databases.engine(teamId).isIndexOnly()) {
			throw ApiException.badRequest(databases.engine(teamId).label() + "의 로그는 읽지 못합니다. 느린 쿼리를 직접 등록하세요.");
		}
		String teamSchema = databases.of(teamId).schema();
		if (!reading.tryAcquire()) {
			throw ApiException.conflict("다른 로그 파일을 읽는 중입니다. 잠시 뒤 다시 올리세요.");
		}
		try {
			Collector collected = new Collector();
			SlowLogReader.read(new BufferedReader(new InputStreamReader(new Limited(log), StandardCharsets.UTF_8)),
					collected::add);
			if (collected.read == 0) {
				throw ApiException.badRequest("슬로우 쿼리 로그에서 쿼리를 찾지 못했습니다. MySQL의 slow_query_log 파일인지 확인하세요.");
			}
			return collected.result(teamSchema, registered(teamId));
		}
		finally {
			reading.release();
		}
	}

	private Map<String, MonitoredQuery> registered(long teamId) {
		Map<String, MonitoredQuery> registered = new HashMap<>();
		for (MonitoredQuery query : queries.findAll(teamId)) {
			QueryShape shape = QueryShape.of(query.getSqlText());
			if (shape != null) {
				registered.putIfAbsent(shape.fingerprint(), query);
			}
		}
		return registered;
	}

	private static class Collector {

		private record Key(String schema, String fingerprint) {
		}

		private static class Total {

			private QueryShape slowest;

			private int count;

			private double totalMs;

			private double maxMs = -1;

			private double totalRows;

		}

		private final Map<Key, Total> totals = new HashMap<>();

		private int read;

		private int notSelect;

		private int unsupported;

		private boolean truncated;

		void add(SlowLogReader.Entry entry) {
			read++;
			QueryShape shape = entry.sql() == null ? null : QueryShape.of(entry.sql());
			if (shape == null) {
				unsupported++;
				return;
			}
			if (!SELECT.matcher(shape.sql()).matches()) {
				notSelect++;
				return;
			}
			Key key = new Key(entry.schema(), shape.fingerprint());
			if (totals.size() >= MAX_SHAPES && !totals.containsKey(key)) {
				truncated = true;
				return;
			}
			Total total = totals.computeIfAbsent(key, each -> new Total());
			total.count++;
			total.totalMs += entry.ms();
			total.totalRows += entry.rowsExamined();
			if (entry.ms() > total.maxMs) {
				total.maxMs = entry.ms();
				total.slowest = shape;
			}
		}

		Result result(String teamSchema, Map<String, MonitoredQuery> registered) {
			List<Group> groups = new ArrayList<>();
			for (var each : totals.entrySet().stream().sorted(Map.Entry.comparingByValue(
					Comparator.comparingDouble((Total total) -> total.totalMs).reversed())).toList()) {
				Total total = each.getValue();
				if (!canRegister(total.slowest)) {
					unsupported += total.count;
					continue;
				}
				if (groups.size() == MAX_GROUPS) {
					truncated = true;
					break;
				}
				String schema = each.getKey().schema();
				MonitoredQuery query = registered.get(each.getKey().fingerprint());
				groups.add(new Group(total.slowest.sql(), total.slowest.params(), schema,
						schema != null && !schema.equals(teamSchema), query == null ? null : query.getId(),
						query == null ? null : query.getName(), total.count, total.totalMs, total.totalMs / total.count,
						total.maxMs, Math.round(total.totalRows / total.count)));
			}
			return new Result(read, notSelect, unsupported, truncated, groups);
		}

		/** 등록할 때와 같은 검사를 통과하는지. 가린 값은 아무 값으로 채운다. */
		private static boolean canRegister(QueryShape shape) {
			List<Object> values = shape.params()
				.stream()
				.map(param -> param.type().equals("number") ? (Object) 1 : "x")
				.toList();
			try {
				SelectParser.parse(SqlText.bind(shape.sql(), values));
				return true;
			}
			catch (InvalidSqlException e) {
				return false;
			}
		}

	}

	/** 크기를 미리 알려주지 않은 요청도 상한에서 멈춘다. */
	private static class Limited extends FilterInputStream {

		private long left = MAX_BYTES;

		Limited(InputStream in) {
			super(in);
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
				throw ApiException.badRequest("로그 파일은 50MB까지 올릴 수 있습니다. 기간을 나눠 올리세요.");
			}
			return count;
		}

	}

}
