package com.querysentinel.sandbox;

import com.querysentinel.advisor.LlmException;
import com.querysentinel.advisor.Suggestion;
import com.querysentinel.advisor.SuggestionService;
import com.querysentinel.common.ApiException;
import com.querysentinel.common.AppInstance;
import com.querysentinel.common.DatabaseUnavailableException;
import com.querysentinel.common.QsProperties;
import com.querysentinel.query.QueryService;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 규칙이 고치지 못한 쿼리를 로컬 LLM에 묻고, 답이 오면 바로 샌드박스 검증을 맡긴다. */
@Service
public class LlmFixService {

	/** OFF는 기능을 끈 것, NONE은 아직 묻지 않은 것이다. DB에는 나머지만 저장한다. */
	public enum Status {

		OFF, NONE, PENDING, RUNNING, DONE, NO_FIX, FAILED

	}

	public record State(Status status, String message) {
	}

	private static final Logger log = LoggerFactory.getLogger(LlmFixService.class);

	/** 하나에 몇 분씩 걸리므로, 더 받으면 언제 끝날지 알 수 없다. */
	private static final int MAX_WAITING = 20;

	private static final String IN_PROGRESS = "status IN ('PENDING', 'RUNNING')";

	private final SuggestionService suggestions;

	private final VerificationService verifications;

	private final QueryService queries;

	private final AppInstance instance;

	private final JdbcClient jdbc;

	private final boolean enabled;

	/** CPU로 추론하면 PC 전체가 느려지므로 한 번에 하나만 묻는다. */
	private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofVirtual().factory());

	LlmFixService(SuggestionService suggestions, VerificationService verifications, QueryService queries,
			AppInstance instance, JdbcClient jdbc, QsProperties properties) {
		this.suggestions = suggestions;
		this.verifications = verifications;
		this.queries = queries;
		this.instance = instance;
		this.jdbc = jdbc;
		this.enabled = properties.llm().enabled();
	}

	/** 규칙이 아무것도 못 찾았거나 캐싱만 권할 때 묻는다. 답은 기다리지 않는다. */
	void askIfNeeded(long teamId, long queryId, List<Suggestion> fromRules) {
		if (!enabled || fromRules.stream().anyMatch(each -> each.getType() != Suggestion.Type.CACHE)) {
			jdbc.sql("DELETE FROM llm_request WHERE query_id = ? AND NOT " + IN_PROGRESS).param(queryId).update();
			return;
		}
		int waiting = jdbc.sql("SELECT COUNT(*) FROM llm_request WHERE " + IN_PROGRESS).query(Integer.class).single();
		if (accept(queryId)) {
			if (waiting >= MAX_WAITING) {
				save(queryId, Status.FAILED, "기다리는 LLM 요청이 " + MAX_WAITING + "개입니다. 끝난 뒤 다시 분석하세요.");
				return;
			}
			worker.execute(() -> run(teamId, queryId));
		}
	}

	State state(long teamId, long queryId) {
		queries.get(teamId, queryId);
		if (!enabled) {
			return new State(Status.OFF, null);
		}
		return jdbc.sql("SELECT status, message FROM llm_request WHERE query_id = ?")
			.param(queryId)
			.query((rs, row) -> new State(Status.valueOf(rs.getString(1)), rs.getString(2)))
			.optional()
			.orElse(new State(Status.NONE, null));
	}

	/** 꺼진 서버가 맡았던 요청을 실패로 바꾼다. */
	@Scheduled(fixedDelay = 30_000)
	void recoverInterrupted() {
		Set<String> alive = instance.alive();
		jdbc.sql("SELECT query_id, instance_id FROM llm_request WHERE " + IN_PROGRESS)
			.query((rs, row) -> alive.contains(rs.getString(2)) ? null : rs.getLong(1))
			.list()
			.forEach(queryId -> {
				if (queryId != null) {
					save(queryId, Status.FAILED, "LLM에 묻는 중에 서버가 꺼졌습니다. 다시 분석하세요.");
				}
			});
	}

	/** 이미 묻고 있는 쿼리면 거짓. 서버가 여러 대여도 한 곳만 참을 받는다. */
	private boolean accept(long queryId) {
		return jdbc.sql("UPDATE llm_request SET status = 'PENDING', message = NULL, instance_id = ? WHERE query_id = ? AND NOT "
				+ IN_PROGRESS).params(instance.id(), queryId).update() > 0
				|| jdbc.sql("INSERT IGNORE INTO llm_request (query_id, status, instance_id) VALUES (?, 'PENDING', ?)")
					.params(queryId, instance.id())
					.update() > 0;
	}

	private void run(long teamId, long queryId) {
		try {
			save(queryId, Status.RUNNING, null);
			SuggestionService.LlmFix fix = suggestions.askLlm(teamId, queryId);
			if (fix.suggestion() == null) {
				save(queryId, Status.NO_FIX, fix.message());
				return;
			}
			if (fix.suggestion().getGuardStatus() == Suggestion.GuardStatus.PASSED) {
				verifications.request(teamId, fix.suggestion().getId());
			}
			save(queryId, Status.DONE, null);
		}
		catch (LlmException | ApiException | DatabaseUnavailableException e) {
			save(queryId, Status.FAILED, e.getMessage());
		}
		catch (RuntimeException e) {
			log.error("쿼리 {}의 LLM 요청 실패", queryId, e);
			save(queryId, Status.FAILED, "서버 오류가 발생했습니다. 로그를 확인하세요.");
		}
	}

	private void save(long queryId, Status status, String message) {
		jdbc.sql("UPDATE llm_request SET status = ?, message = ? WHERE query_id = ?")
			.params(status.name(), message, queryId)
			.update();
	}

	@PreDestroy
	void shutdown() {
		worker.shutdownNow();
	}

}
