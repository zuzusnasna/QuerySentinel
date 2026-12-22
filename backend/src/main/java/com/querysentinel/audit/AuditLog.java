package com.querysentinel.audit;

import java.time.LocalDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/** 작업 기록. 비밀번호와 쿼리 파라미터는 남기지 않는다. */
@Component
public class AuditLog {

	/** @param action "POST /api/queries/{id}/check"처럼 메서드와 주소. @param status 응답 코드 */
	public record Entry(long id, LocalDateTime at, String username, String action, String detail, int status, String ip) {
	}

	static final String NOTE = AuditLog.class.getName() + ".note";

	private static final Logger log = LoggerFactory.getLogger(AuditLog.class);

	private static final int MAX_DETAIL = 1000;

	private static final int PAGE = 50;

	private final JdbcClient jdbc;

	AuditLog(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** 지금 요청의 기록에 무엇을 대상으로 했는지 덧붙인다. */
	public static void note(String detail) {
		RequestContextHolder.currentRequestAttributes().setAttribute(NOTE, detail, RequestAttributes.SCOPE_REQUEST);
	}

	/**
	 * 작업은 이미 끝났으므로, 기록하지 못해도 응답은 바꾸지 않고 서버 로그에 남긴다.
	 * @param teamId 작업한 사람의 팀. 누구인지 알 수 없는 로그인 실패면 null
	 */
	public void record(Long teamId, String username, String action, String detail, int status, String ip) {
		try {
			jdbc.sql("INSERT INTO audit_log (at, team_id, username, action, detail, status, ip) VALUES (?, ?, ?, ?, ?, ?, ?)")
				.params(LocalDateTime.now(), teamId, username, action,
						detail != null && detail.length() > MAX_DETAIL ? detail.substring(0, MAX_DETAIL) : detail, status, ip)
				.update();
		}
		catch (DataAccessException e) {
			log.error("작업 기록을 저장하지 못했습니다: {} {} {}", username, action, status, e);
		}
	}

	/** 한 팀의 기록을 새것부터 한 쪽. @param unknownToo 팀을 알 수 없는 로그인 실패도 줄지. @param before 이 번호보다 앞선 기록만. @param username 비어 있으면 모두 */
	List<Entry> find(long teamId, boolean unknownToo, Long before, String username) {
		return jdbc.sql("""
				SELECT id, at, username, action, detail, status, ip FROM audit_log
				WHERE id < :before AND (team_id = :teamId OR (:unknownToo AND team_id IS NULL))
				  AND (:username = '' OR username = :username)
				ORDER BY id DESC LIMIT :page""")
			.param("teamId", teamId)
			.param("unknownToo", unknownToo)
			.param("before", before == null ? Long.MAX_VALUE : before)
			.param("username", username)
			.param("page", PAGE)
			.query(Entry.class)
			.list();
	}

}
