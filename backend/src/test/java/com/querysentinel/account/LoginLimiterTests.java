package com.querysentinel.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LoginLimiterTests {

	private final Clock clock = mock();

	private final LoginLimiter limiter = new LoginLimiter(clock);

	@BeforeEach
	void start() {
		when(clock.instant()).thenReturn(Instant.EPOCH);
	}

	@Test
	void blocksAfterRepeatedFailuresUntilWindowEnds() {
		fail(LoginLimiter.MAX_FAILURES - 1);
		assertThat(limiter.isBlocked("kim")).isFalse();
		fail(1);
		assertThat(limiter.isBlocked("kim")).isTrue();
		when(clock.instant()).thenReturn(Instant.EPOCH.plus(LoginLimiter.WINDOW));
		assertThat(limiter.isBlocked("kim")).isFalse();
		fail(1);
		assertThat(limiter.isBlocked("kim")).isFalse();
	}

	@Test
	void successClearsFailures() {
		fail(LoginLimiter.MAX_FAILURES - 1);
		limiter.succeeded("kim");
		fail(1);
		assertThat(limiter.isBlocked("kim")).isFalse();
	}

	@Test
	void oneBlockedAccountDoesNotBlockOthersButGuessingManyNamesDoes() {
		fail(LoginLimiter.MAX_FAILURES);
		assertThat(limiter.isBlocked(" KIM ")).isTrue();
		assertThat(limiter.isBlocked("lee")).isFalse();
		for (int i = 0; i < LoginLimiter.MAX_TOTAL_FAILURES; i++) {
			limiter.failed("guess" + i);
		}
		assertThat(limiter.isBlocked("lee")).isTrue();
	}

	private void fail(int times) {
		for (int i = 0; i < times; i++) {
			limiter.failed("kim");
		}
	}

}
