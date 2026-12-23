package com.querysentinel.sandbox;

import com.querysentinel.advisor.LlmAttempt;
import com.querysentinel.advisor.LlmException;
import com.querysentinel.advisor.Suggestion;
import com.querysentinel.advisor.SuggestionService;
import com.querysentinel.common.ApiException;
import com.querysentinel.common.AppInstance;
import com.querysentinel.common.DatabaseUnavailableException;
import com.querysentinel.common.Engine;
import com.querysentinel.common.QsProperties;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.MeasurementRepository;
import com.querysentinel.query.QueryService;
import com.querysentinel.team.TeamDatabases;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** 규칙이 고치지 못한 쿼리를 로컬 LLM에 묻고, 답을 샌드박스에서 잰다. 효과가 없으면 그 결과를 알려 주고 다시 묻는다. */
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

	/** 답이 틀리면 실측 결과를 알려 주고 다시 묻는다. 이만큼 물어도 안 되면 그만둔다. */
	private static final int MAX_ATTEMPTS = 3;

	private static final Duration VERIFICATION_POLL = Duration.ofMillis(500);

	private static final String IN_PROGRESS = "status IN ('PENDING', 'RUNNING')";

	private final SuggestionService suggestions;

	private final VerificationService verifications;

	private final MeasurementRepository measurements;

	private final QueryService queries;

	private final TeamDatabases databases;

	private final AppInstance instance;

	private final JdbcClient jdbc;

	private final boolean enabled;

	/** CPU로 추론하면 PC 전체가 느려지므로 한 번에 하나만 묻는다. */
	private final ExecutorService worker = Executors.newSingleThreadExecutor(Thread.ofVirtual().factory());

	LlmFixService(SuggestionService suggestions, VerificationService verifications,
			MeasurementRepository measurements, QueryService queries, TeamDatabases databases,
			AppInstance instance, JdbcClient jdbc, QsProperties properties) {
		this.suggestions = suggestions;
		this.verifications = verifications;
		this.measurements = measurements;
		this.queries = queries;
		this.databases = databases;
		this.instance = instance;
		this.jdbc = jdbc;
		this.enabled = properties.llm().enabled();
	}

	/** 규칙이 아무것도 못 찾았거나 캐싱만 권할 때, 규칙의 수정안이 실측에서 모두 효과가 없었을 때 묻는다. 답은 기다리지 않는다. */
	void askIfNeeded(long teamId, long queryId, List<Suggestion> fromRules) {
		List<Suggestion> fixes = fromRules.stream().filter(each -> each.getType() != Suggestion.Type.CACHE).toList();
		if (!isAvailable(teamId) || !fixes.stream().allMatch(this::isProvenUseless)) {
			jdbc.sql("DELETE FROM llm_request WHERE query_id = ? AND NOT " + IN_PROGRESS).param(queryId).update();
			return;
		}
		int waiting = jdbc.sql("SELECT COUNT(*) FROM llm_request WHERE " + IN_PROGRESS).query(Integer.class).single();
		if (accept(queryId)) {
			if (waiting >= MAX_WAITING) {
				save(queryId, Status.FAILED, "기다리는 LLM 요청이 " + MAX_WAITING + "개입니다. 끝난 뒤 다시 분석하세요.");
				return;
			}
			Set<Long> failedRules = fixes.stream().map(Suggestion::getId).collect(Collectors.toSet());
			worker.execute(() -> run(teamId, queryId, failedRules));
		}
	}

	/** 규칙의 수정안을 검증했는데 효과가 없으면 LLM에 묻는다. */
	@EventListener
	void askWhenRulesFail(VerificationService.Finished finished) {
		if (!isAvailable(finished.teamId())) {
			return;
		}
		List<Suggestion> current = suggestions.findShown(finished.teamId(), finished.queryId())
			.stream()
			.filter(each -> !each.isSuperseded())
			.toList();
		boolean rulesFailed = current.stream().anyMatch(each -> !each.isFromLlm() && isProvenUseless(each));
		if (rulesFailed && current.stream().noneMatch(Suggestion::isFromLlm)) {
			askIfNeeded(finished.teamId(), finished.queryId(), current);
		}
	}

	private boolean isProvenUseless(Suggestion suggestion) {
		return verifications.latest(suggestion.getId())
			.map(Verification::getStatus)
			.filter(status -> status == Verification.Status.NO_IMPROVEMENT || status == Verification.Status.FAILED)
			.isPresent();
	}

	State state(long teamId, long queryId) {
		queries.get(teamId, queryId);
		if (!isAvailable(teamId)) {
			return new State(Status.OFF, null);
		}
		return jdbc.sql("SELECT status, message FROM llm_request WHERE query_id = ?")
			.param(queryId)
			.query((rs, row) -> new State(Status.valueOf(rs.getString(1)), rs.getString(2)))
			.optional()
			.orElse(new State(Status.NONE, null));
	}

	/** 프롬프트와 힌트를 MySQL로만 만들고 평가했으므로 PostgreSQL에는 묻지 않는다. */
	private boolean isAvailable(long teamId) {
		return enabled && databases.engine(teamId) == Engine.MYSQL;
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

	private void run(long teamId, long queryId, Set<Long> failedRules) {
		try {
			save(queryId, Status.RUNNING, null);
			String failure = askUntilProven(teamId, queryId, failedRules);
			save(queryId, failure == null ? Status.DONE : Status.NO_FIX, failure);
		}
		catch (LlmException | ApiException | DatabaseUnavailableException e) {
			save(queryId, Status.FAILED, e.getMessage());
		}
		catch (InterruptedException e) {
			// 서버가 꺼지는 중이다. 남은 요청은 recoverInterrupted가 실패로 바꾼다
			Thread.currentThread().interrupt();
		}
		catch (RuntimeException e) {
			log.error("쿼리 {}의 LLM 요청 실패", queryId, e);
			save(queryId, Status.FAILED, "서버 오류가 발생했습니다. 로그를 확인하세요.");
		}
	}

	/** @return 실측에서 효과를 확인한 답을 받지 못한 이유. 받았으면 null */
	private String askUntilProven(long teamId, long queryId, Set<Long> failedRules) throws InterruptedException {
		List<LlmAttempt> attempts = new ArrayList<>();
		while (true) {
			SuggestionService.LlmFix fix = suggestions.askLlm(teamId, queryId, attempts, failedRules);
			if (fix.finished()) {
				return fix.message();
			}
			String problem = fix.message();
			Measurement before = null;
			Measurement after = null;
			if (fix.suggestion() != null) {
				Suggestion suggestion = fix.suggestion();
				problem = suggestion.getGuardReason();
				if (suggestion.getGuardStatus() == Suggestion.GuardStatus.PASSED) {
					Verification verification = verify(teamId, suggestion.getId());
					if (verification.getStatus() == Verification.Status.VERIFIED || verification.getStatus() == Verification.Status.SKIPPED) {
						return null;
					}
					problem = verification.getMessage();
					before = measurement(verification.getBeforeId());
					after = measurement(verification.getAfterId());
				}
			}
			attempts.add(LlmAttempt.of(fix.content(), problem, before, after));
			if (attempts.size() >= MAX_ATTEMPTS) {
				return "로컬 LLM에 " + MAX_ATTEMPTS + "번 물었지만 실측에서 효과가 있는 수정안을 받지 못했습니다."
						+ (problem == null ? "" : " 마지막 답: " + problem);
			}
		}
	}

	private Verification verify(long teamId, long suggestionId) throws InterruptedException {
		Verification verification = verifications.request(teamId, suggestionId);
		while (Verification.Status.IN_PROGRESS.contains(verification.getStatus())) {
			Thread.sleep(VERIFICATION_POLL);
			verification = verifications.get(teamId, verification.getId());
		}
		return verification;
	}

	private Measurement measurement(Long id) {
		return id == null ? null : measurements.findById(id).orElse(null);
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
