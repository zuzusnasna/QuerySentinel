package com.querysentinel.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.querysentinel.ToolDatabase;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LoginLimiterTests {

	private final Clock clock = mock();

	private final LoginLimiter limiter = new LoginLimiter(ToolDatabase.jdbc(), clock);

	/** 다른 서버. DB만 함께 쓴다 */
	private final LoginLimiter other = new LoginLimiter(ToolDatabase.jdbc(), clock);

	private final String ip = UUID.randomUUID().toString();

	private final String kim = "kim-" + UUID.randomUUID();

	@BeforeEach
	void start() {
		when(clock.instant()).thenReturn(Instant.EPOCH);
	}

	@Test
	void blocksOnEveryServerUntilTheMinuteEnds() {
		fail(LoginLimiter.MAX_FAILURES - 1);
		assertThat(other.isBlocked(kim, ip)).isFalse();
		fail(1);
		assertThat(other.isBlocked(" " + kim.toUpperCase() + " ", ip)).isTrue();
		when(clock.instant()).thenReturn(Instant.EPOCH.plusSeconds(60));
		assertThat(other.isBlocked(kim, ip)).isFalse();
	}

	@Test
	void successClearsFailures() {
		fail(LoginLimiter.MAX_FAILURES - 1);
		other.succeeded(kim, ip);
		fail(1);
		assertThat(limiter.isBlocked(kim, ip)).isFalse();
	}

	@Test
	void attackerElsewhereDoesNotLockOutTheOwner() {
		fail(LoginLimiter.MAX_FAILURES);
		assertThat(limiter.isBlocked(kim, "office")).isFalse();
		assertThat(limiter.isBlocked("lee", ip)).isFalse();
	}

	@Test
	void guessingManyNamesOrFromManyAddressesIsBlocked() {
		for (int i = 0; i < LoginLimiter.MAX_PER_ADDRESS; i++) {
			limiter.failed("guess" + i, ip);
		}
		assertThat(limiter.isBlocked("lee", ip)).isTrue();
		for (int i = 0; i < LoginLimiter.MAX_PER_ACCOUNT; i++) {
			limiter.failed(kim, UUID.randomUUID().toString());
		}
		assertThat(limiter.isBlocked(kim, "office")).isTrue();
	}

	private void fail(int times) {
		for (int i = 0; i < times; i++) {
			limiter.failed(kim, ip);
		}
	}

}
