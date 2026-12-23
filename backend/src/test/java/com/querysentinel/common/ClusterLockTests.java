package com.querysentinel.common;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.ToolDatabase;
import com.querysentinel.common.ClusterLock.Name;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/** 서버 두 대를 잠금 두 개로 흉내 낸다. 서로 DB만 함께 쓴다. */
class ClusterLockTests {

	private final ClusterLock one = lock();

	private final ClusterLock two = lock();

	@Test
	void onlyOneServerHoldsTheSameName() {
		try (ClusterLock.Held held = one.tryAcquire(Name.REQUEST, "a", Duration.ZERO)) {
			assertThat(held).isNotNull();
			assertThat(two.tryAcquire(Name.REQUEST, "a", Duration.ZERO)).isNull();
			assertThat(CompletableFuture.supplyAsync(() -> one.tryAcquire(Name.REQUEST, "a", Duration.ZERO)).join()).isNull();
		}
		try (ClusterLock.Held held = two.tryAcquire(Name.REQUEST, "a", Duration.ZERO)) {
			assertThat(held).isNotNull();
		}
	}

	@Test
	void waitsForTheOtherServer() throws Exception {
		ClusterLock.Held held = one.tryAcquire(Name.REQUEST, "a", Duration.ZERO);
		CompletableFuture<Boolean> waiting = CompletableFuture.supplyAsync(() -> {
			try (ClusterLock.Held turn = two.tryAcquire(Name.REQUEST, "a", Duration.ofSeconds(20))) {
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
		one.tryAcquire(Name.REQUEST, "a", Duration.ZERO);
		one.close();
		try (ClusterLock.Held held = two.tryAcquire(Name.REQUEST, "a", Duration.ofSeconds(20))) {
			assertThat(held).isNotNull();
		}
	}

	@Test
	void differentScopesAreHeldTogetherUpToTheLimit() {
		try (ClusterLock.Held a = one.tryAcquire(Name.CHECK, "a", Duration.ZERO);
				ClusterLock.Held b = one.tryAcquire(Name.CHECK, "b", Duration.ZERO)) {
			assertThat(a).isNotNull();
			assertThat(b).isNotNull();
			assertThat(one.tryAcquire(Name.CHECK, "c", Duration.ofMillis(100))).isNull();
			// CHECK가 꽉 차도 그 안에서 잡는 MEASURE는 막히지 않는다
			try (ClusterLock.Held inner = one.tryAcquire(Name.MEASURE, "a", Duration.ofSeconds(5))) {
				assertThat(inner).isNotNull();
			}
			assertThat(two.tryAcquire(Name.CHECK, "a", Duration.ZERO)).isNull();
		}
		try (ClusterLock.Held c = one.tryAcquire(Name.CHECK, "c", Duration.ZERO)) {
			assertThat(c).isNotNull();
		}
	}

	private static ClusterLock lock() {
		return new ClusterLock(ToolDatabase.properties(), new QsProperties(null, null, null,
				new QsProperties.Measure(1, 1, 2), null, null, null, null, null));
	}

}
