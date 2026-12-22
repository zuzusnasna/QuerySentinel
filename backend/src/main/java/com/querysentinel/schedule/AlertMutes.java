package com.querysentinel.schedule;

import com.querysentinel.judge.Status;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** 사람이 확인해서 알림을 잠시 끈 쿼리 */
@Component
public class AlertMutes {

	/** @param status 끌 때의 판정. 이보다 나빠지면 알린다 */
	public record Mute(Status status, LocalDateTime until, String by) {

		boolean covers(Status now) {
			return now != Status.OK && now.compareTo(status) <= 0;
		}

	}

	private final JdbcClient jdbc;

	AlertMutes(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** 쿼리 번호 → 아직 끝나지 않은 것만 */
	public Map<Long, Mute> ofTeam(long teamId) {
		Map<Long, Mute> mutes = new HashMap<>();
		jdbc.sql("""
				SELECT m.* FROM alert_mute m JOIN monitored_query q ON q.id = m.query_id
				WHERE q.team_id = ? AND m.muted_until > ?""")
			.params(teamId, LocalDateTime.now())
			.query((rs, row) -> mutes.put(rs.getLong("query_id"), new Mute(Status.valueOf(rs.getString("status")),
					rs.getObject("muted_until", LocalDateTime.class), rs.getString("muted_by"))))
			.list();
		return mutes;
	}

	void mute(long queryId, Mute mute) {
		jdbc.sql("REPLACE INTO alert_mute (query_id, status, muted_until, muted_by) VALUES (?, ?, ?, ?)")
			.params(queryId, mute.status().name(), mute.until(), mute.by())
			.update();
	}

	void unmute(long queryId) {
		jdbc.sql("DELETE FROM alert_mute WHERE query_id = ?").param(queryId).update();
	}

}
