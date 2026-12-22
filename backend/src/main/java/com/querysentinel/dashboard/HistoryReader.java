package com.querysentinel.dashboard;

import com.querysentinel.judge.Status;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 목록 화면의 추이. 쿼리 수만큼 나눠 묻지 않고, 실행 계획 같은 큰 컬럼을 뺀 채 한 번에 읽는다. */
@Component
class HistoryReader {

	private static final String RECENT = """
			SELECT recent.query_id, recent.status, m.exec_time_ms, m.rows_examined, recent.checked_at
			FROM (
			  SELECT id, query_id, status, current_id, checked_at,
			         ROW_NUMBER() OVER (PARTITION BY query_id ORDER BY id DESC) AS nth
			  FROM check_result WHERE query_id IN (:queryIds)
			) AS recent
			LEFT JOIN measurement m ON m.id = recent.current_id
			WHERE recent.nth <= 30
			ORDER BY recent.id
			""";

	private final JdbcClient jdbc;

	HistoryReader(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** 쿼리마다 최근 점검 30회를 오래된 순서로 준다. */
	Map<Long, List<HistoryPoint>> recent(Collection<Long> queryIds) {
		Map<Long, List<HistoryPoint>> byQuery = new HashMap<>();
		if (queryIds.isEmpty()) {
			return byQuery;
		}
		jdbc.sql(RECENT).param("queryIds", queryIds).query(rs -> {
			HistoryPoint point = new HistoryPoint(Status.valueOf(rs.getString(2)), rs.getObject(3, Double.class),
					rs.getObject(4, Long.class), rs.getObject(5, LocalDateTime.class));
			byQuery.computeIfAbsent(rs.getLong(1), id -> new ArrayList<>()).add(point);
		});
		return byQuery;
	}

}
