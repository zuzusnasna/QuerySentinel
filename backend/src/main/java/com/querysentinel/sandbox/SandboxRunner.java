package com.querysentinel.sandbox;

import com.querysentinel.common.DatabaseUnavailableException;
import com.querysentinel.measure.MeasurementFailedException;
import jakarta.annotation.PreDestroy;
import java.sql.SQLException;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** 샌드박스 작업을 한 번에 하나씩 백그라운드에서 돌린다. 겹쳐 돌면 서로의 측정 시간을 늘리기 때문이다. */
@Component
public class SandboxRunner {

	public interface Work {

		void run() throws SQLException;

	}

	/** @param skipped 고장이 아니라 복제 상한 같은 이유로 하지 않았으면 참 */
	public record Failure(boolean skipped, String message) {
	}

	private static final Logger log = LoggerFactory.getLogger(SandboxRunner.class);

	private final SandboxSchema sandbox;

	private final ExecutorService worker = Executors.newSingleThreadExecutor();

	SandboxRunner(SandboxSchema sandbox) {
		this.sandbox = sandbox;
	}

	/** 같은 작업 스레드에서 정리해, 정리가 끝나기 전에 새 작업이 시작되지 않게 한다. */
	@EventListener(ApplicationReadyEvent.class)
	void dropLeftovers() {
		worker.execute(() -> {
			try {
				sandbox.dropLeftovers();
			}
			catch (DatabaseUnavailableException e) {
				log.warn("샌드박스 DB에 연결하지 못해 남은 스키마를 정리하지 못했습니다.");
			}
		});
	}

	public void submit(Runnable task) {
		worker.execute(task);
	}

	/** 작업을 실행하고, 끝나면 성공과 실패에 상관없이 임시 스키마를 지운다. 성공하면 비어 있다. */
	public Optional<Failure> run(String key, Work work) {
		try {
			work.run();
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
			sandbox.drop(key);
		}
	}

	@PreDestroy
	void shutdown() {
		worker.shutdownNow();
	}

}
