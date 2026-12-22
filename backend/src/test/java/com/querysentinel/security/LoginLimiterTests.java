package com.querysentinel.security;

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
		assertThat(limiter.isBlocked()).isFalse();
		fail(1);
		assertThat(limiter.isBlocked()).isTrue();
		when(clock.instant()).thenReturn(Instant.EPOCH.plus(LoginLimiter.WINDOW));
		assertThat(limiter.isBlocked()).isFalse();
		fail(1);
		assertThat(limiter.isBlocked()).isFalse();
	}

	@Test
	void successClearsFailures() {
		fail(LoginLimiter.MAX_FAILURES - 1);
		limiter.succeeded();
		fail(1);
		assertThat(limiter.isBlocked()).isFalse();
	}

	private void fail(int times) {
		for (int i = 0; i < times; i++) {
			limiter.failed();
		}
	}

}
