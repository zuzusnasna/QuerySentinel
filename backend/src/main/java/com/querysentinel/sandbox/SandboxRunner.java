package com.querysentinel.sandbox;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.ClusterLock.Name;
import com.querysentinel.common.DatabaseUnavailableException;
import com.querysentinel.measure.MeasurementFailedException;
import com.querysentinel.team.TeamDatabase;
import com.querysentinel.team.TeamDatabases;
import com.querysentinel.team.TeamTurns;
import jakarta.annotation.PreDestroy;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 샌드박스 작업을 DB 서버마다 한 번에 하나씩 백그라운드에서 돌린다. 겹쳐 돌면 서로의 측정 시간을 늘리기 때문이다. */
@Component
public class SandboxRunner {

	public interface Work {

		void run(TeamDatabase database) throws SQLException;

	}

	/** @param skipped 고장이 아니라 복제 상한 같은 이유로 하지 않았으면 참 */
	public record Failure(boolean skipped, String message) {
	}

	private static final Logger log = LoggerFactory.getLogger(SandboxRunner.class);

	/** 앞에 쌓인 작업이 이만큼 지나도 끝나지 않으면 포기한다. */
	private static final Duration MAX_WAIT = Duration.ofHours(6);

	/** 정리는 매시간 다시 하므로, 작업 중인 DB 서버는 오래 기다리지 않고 넘긴다. */
	private static final Duration CLEANUP_WAIT = Duration.ofMinutes(1);

	private final TeamTurns turns;

	private final SandboxSchema sandbox;

	private final TeamDatabases databases;

	/** 순서는 TeamTurns가 정한다. 기다리는 작업이 많을 수 있어 가상 스레드를 쓴다. */
	private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();

	SandboxRunner(TeamTurns turns, SandboxSchema sandbox, TeamDatabases databases) {
		this.databases = databases;
		this.turns = turns;
		this.sandbox = sandbox;
	}

	/** 꺼진 서버가 남긴 스키마를 지운다. 작업과 같은 잠금 안에서 정리해, 다른 서버가 쓰는 스키마를 지우지 않게 한다. */
	@Scheduled(fixedDelay = 1, timeUnit = TimeUnit.HOURS)
	void dropLeftovers() {
		workers.execute(() -> {
			try {
				databases.connected().forEach(this::dropLeftovers);
			}
			catch (DataAccessException e) {
				log.warn("도구 DB에 연결하지 못해 남은 스키마를 정리하지 못했습니다.");
			}
		});
	}

	/** 한 팀의 DB가 꺼져 있어도 나머지는 정리한다. */
	private void dropLeftovers(long teamId) {
		try (TeamTurns.Turn turn = turns.tryAcquire(Name.SANDBOX, teamId, CLEANUP_WAIT)) {
			if (turn != null) {
				sandbox.dropLeftovers(turn.database());
			}
		}
		catch (DatabaseUnavailableException | ApiException e) {
			log.warn("팀 {}의 DB에 남은 스키마를 정리하지 못했습니다: {}", teamId, e.getMessage());
		}
	}

	public void submit(Runnable task) {
		workers.execute(task);
	}

	/** 차례가 오면 작업을 실행하고, 끝나면 성공과 실패에 상관없이 임시 스키마를 지운다. 성공하면 비어 있다. */
	public Optional<Failure> run(long teamId, String key, Runnable started, Work work) {
		try (TeamTurns.Turn turn = turns.tryAcquire(Name.SANDBOX, teamId, MAX_WAIT)) {
			if (turn == null) {
				return Optional.of(new Failure(false, "앞선 작업이 끝나지 않아 실행하지 못했습니다. 다시 실행하세요."));
			}
			started.run();
			return runAlone(turn.database(), key, work);
		}
		catch (DatabaseUnavailableException | ApiException e) {
			return Optional.of(new Failure(false, "실행하지 못했습니다: " + e.getMessage()));
		}
	}

	private Optional<Failure> runAlone(TeamDatabase database, String key, Work work) {
		try {
			work.run(database);
			return Optional.empty();
		}
		catch (SandboxSkippedException e) {
			return Optional.of(new Failure(true, e.getMessage()));
		}
		catch (SQLException | MeasurementFailedException | DatabaseUnavailableException e) {
			return Optional.of(new Failure(false, "샌드박스에서 실행하지 못했습니다: " + e.getMessage()));
		}
		catch (RuntimeException e) {
			log.error("샌드박스 작업 {} 실패", key, e);
			return Optional.of(new Failure(false, "서버 오류가 발생했습니다. 로그를 확인하세요."));
		}
		finally {
			sandbox.drop(database, key);
		}
	}

	@PreDestroy
	void shutdown() {
		workers.shutdownNow();
	}

}
