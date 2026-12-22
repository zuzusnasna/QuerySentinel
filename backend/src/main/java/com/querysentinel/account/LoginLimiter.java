package com.querysentinel.account;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 비밀번호를 연달아 틀리면 그 계정의 로그인을 잠시 막는다. 접속 주소는 프록시 뒤에서 속일 수 있어 세지 않는다.
 * 여러 아이디를 돌려 가며 시도하는 것도 막으려고 전체 실패도 센다. 이미 로그인한 사용자는 영향을 받지 않는다.
 */
@Component
public class LoginLimiter {

	public static final String BLOCKED = "비밀번호를 여러 번 틀렸습니다. 1분 뒤에 다시 시도하세요.";

	private static final Logger log = LoggerFactory.getLogger(LoginLimiter.class);

	static final int MAX_FAILURES = 10;

	static final int MAX_TOTAL_FAILURES = 100;

	static final Duration WINDOW = Duration.ofMinutes(1);

	private final Clock clock;

	/** 전체 실패 수를 넘으면 더 받지 않으므로 크기도 그만큼으로 묶인다. */
	private final Map<String, Integer> failures = new HashMap<>();

	private int total;

	private Instant windowEnd = Instant.MIN;

	LoginLimiter() {
		this(Clock.systemUTC());
	}

	LoginLimiter(Clock clock) {
		this.clock = clock;
	}

	public synchronized boolean isBlocked(String username) {
		return clock.instant().isBefore(windowEnd)
				&& (total >= MAX_TOTAL_FAILURES || failures.getOrDefault(key(username), 0) >= MAX_FAILURES);
	}

	public synchronized void failed(String username) {
		if (!clock.instant().isBefore(windowEnd)) {
			failures.clear();
			total = 0;
			windowEnd = clock.instant().plus(WINDOW);
		}
		total++;
		int count = failures.merge(key(username), 1, Integer::sum);
		log.warn("비밀번호 확인 실패 (이 계정 {}회째, 전체 {}회째)", count, total);
	}

	public synchronized void succeeded(String username) {
		failures.remove(key(username));
	}

	private static String key(String username) {
		return username == null ? "" : username.strip().toLowerCase(Locale.ROOT);
	}

}
