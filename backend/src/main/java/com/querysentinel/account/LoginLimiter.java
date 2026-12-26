package com.querysentinel.account;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 비밀번호를 연달아 틀리면 잠시 막는다. 실패 수는 DB에 두어 서버가 여러 대여도 함께 센다. 한 곳에서 틀린 것이 다른
 * 곳의 같은 사람이나 모두를 막지 않게 계정과 주소를 묶어 세고, 여러 곳에서 나눠 시도하는 것은 더 큰 한도로 막는다.
 * 이미 로그인한 사용자는 영향을 받지 않는다.
 */
@Component
public class LoginLimiter {

	public static final String BLOCKED = "비밀번호를 여러 번 틀렸습니다. 1분 뒤에 다시 시도하세요.";

	private static final Logger log = LoggerFactory.getLogger(LoginLimiter.class);

	/** 한 주소에서 한 계정 */
	static final int MAX_FAILURES = 10;

	/** 한 주소에서 모든 계정. 사무실처럼 여러 사람이 한 주소를 쓰는 경우를 감안한다 */
	static final int MAX_PER_ADDRESS = 50;

	/** 모든 주소에서 한 계정 */
	static final int MAX_PER_ACCOUNT = 100;

	/** 한 주소에서 틀리거나 쓸 수 없는 API 토큰 */
	static final int MAX_TOKEN_FAILURES = 20;

	private record Limit(byte[] bucket, int max) {
	}

	private final JdbcClient jdbc;

	private final Clock clock;

	@Autowired
	LoginLimiter(JdbcClient jdbc) {
		this(jdbc, Clock.systemUTC());
	}

	LoginLimiter(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	public boolean isBlocked(String username, String ip) {
		return limits(username, ip).stream()
			.anyMatch(limit -> jdbc.sql("SELECT failures FROM login_failure WHERE bucket = ? AND minute = ?")
				.params(limit.bucket(), minute())
				.query(Integer.class)
				.optional()
				.orElse(0) >= limit.max());
	}

	public void failed(String username, String ip) {
		for (Limit limit : limits(username, ip)) {
			count(limit.bucket());
		}
		log.warn("비밀번호 확인 실패 ({})", ip);
	}

	public boolean isTokenBlocked(String ip) {
		return jdbc.sql("SELECT failures FROM login_failure WHERE bucket = ? AND minute = ?")
			.params(tokenBucket(ip), minute())
			.query(Integer.class)
			.optional()
			.orElse(0) >= MAX_TOKEN_FAILURES;
	}

	/** 로그인과 따로 센다. 같은 주소의 CI가 실패해도 사람의 로그인은 막지 않는다. */
	public void tokenFailed(String ip) {
		count(tokenBucket(ip));
		log.warn("API 토큰 확인 실패 ({})", ip);
	}

	public void succeeded(String username, String ip) {
		jdbc.sql("DELETE FROM login_failure WHERE bucket = ? AND minute = ?")
			.params(limits(username, ip).getFirst().bucket(), minute())
			.update();
	}

	@Scheduled(fixedDelay = 300_000, initialDelay = 300_000)
	void forget() {
		jdbc.sql("DELETE FROM login_failure WHERE minute < ?").param(minute() - 1).update();
	}

	private void count(byte[] bucket) {
		jdbc.sql("INSERT INTO login_failure (bucket, minute, failures) VALUES (?, ?, 1) "
				+ "ON DUPLICATE KEY UPDATE failures = failures + 1").params(bucket, minute()).update();
	}

	private static byte[] tokenBucket(String ip) {
		return hash("token " + ip);
	}

	private long minute() {
		return clock.instant().getEpochSecond() / 60;
	}

	private static List<Limit> limits(String username, String ip) {
		String name = username == null ? "" : username.strip().toLowerCase(Locale.ROOT);
		return List.of(new Limit(hash("both " + ip + " " + name), MAX_FAILURES),
				new Limit(hash("address " + ip), MAX_PER_ADDRESS), new Limit(hash("account " + name), MAX_PER_ACCOUNT));
	}

	private static byte[] hash(String key) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

}
