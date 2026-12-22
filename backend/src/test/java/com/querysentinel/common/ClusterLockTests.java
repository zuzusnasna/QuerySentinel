package com.querysentinel.common;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.ToolDatabase;
import com.querysentinel.common.ClusterLock.Name;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/** 서버 두 대를 잠금 두 개로 흉내 낸다. 서로 DB만 함께 쓴다. */
class ClusterLockTests {

	private final ClusterLock one = new ClusterLock(ToolDatabase.properties());

	private final ClusterLock two = new ClusterLock(ToolDatabase.properties());

	@Test
	void onlyOneServerHoldsTheSameName() {
		try (ClusterLock.Held held = one.tryAcquire(Name.REQUEST, Duration.ZERO)) {
			assertThat(held).isNotNull();
			assertThat(two.tryAcquire(Name.REQUEST, Duration.ZERO)).isNull();
			assertThat(CompletableFuture.supplyAsync(() -> one.tryAcquire(Name.REQUEST, Duration.ZERO)).join()).isNull();
		}
		try (ClusterLock.Held held = two.tryAcquire(Name.REQUEST, Duration.ZERO)) {
			assertThat(held).isNotNull();
		}
	}

	@Test
	void waitsForTheOtherServer() throws Exception {
		ClusterLock.Held held = one.tryAcquire(Name.REQUEST, Duration.ZERO);
		CompletableFuture<Boolean> waiting = CompletableFuture.supplyAsync(() -> {
			try (ClusterLock.Held turn = two.tryAcquire(Name.REQUEST, Duration.ofSeconds(20))) {
				return turn != null;
			}
		});
		Thread.sleep(300);
		assertThat(waiting).isNotDone();
		held.close();
		assertThat(waiting.join()).isTrue();
	}

	@Test
	void deadServerReleasesTheLock() {
		one.tryAcquire(Name.REQUEST, Duration.ZERO);
		one.close();
		try (ClusterLock.Held held = two.tryAcquire(Name.REQUEST, Duration.ofSeconds(20))) {
			assertThat(held).isNotNull();
		}
	}

}
