package com.querysentinel.advisor;

import com.querysentinel.advisor.Suggestion.Type;
import com.querysentinel.measure.Measurement;
import com.querysentinel.query.SelectParser;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Redis 캐싱 규칙: 많이 읽고 적게 돌려주는 쿼리는 인덱스로 줄이는 데 한계가 있어 결과를 캐시한다.
 * EXPLAIN으로 효과를 잴 수 없으므로 샌드박스 검증 대상이 아니다.
 */
final class CacheRule {

	private static final long MIN_ROWS_EXAMINED = 10_000;

	private static final long MIN_REDUCTION = 100;

	private static final int MAX_ROWS_TO_CACHE = 1_000;

	private static final int TTL_SECONDS = 60;

	private CacheRule() {
	}

	static Optional<Draft> suggest(AdvisorInput input) {
		Measurement current = input.current();
		long returned = Math.max(current.getRowsReturned(), 1);
		if (current.getRowsExamined() < MIN_ROWS_EXAMINED || current.getRowsReturned() > MAX_ROWS_TO_CACHE
				|| current.getRowsExamined() / returned < MIN_REDUCTION) {
			return Optional.empty();
		}
		Set<String> tables = SelectParser.parse(input.sql()).tables();
		String key = "query:" + String.join("+", tables) + ":" + hash(input.sql());
		String guide = """
				# 조회: 있으면 그대로 쓰고, 없으면 DB를 조회해 저장
				GET %1$s
				SET %1$s "<결과 JSON>" EX %2$d NX

				# 무효화: %3$s 테이블을 바꾸는 트랜잭션이 커밋된 뒤
				DEL %1$s

				// Spring Boot (spring-boot-starter-data-redis, @EnableCaching)
				spring.cache.type=redis
				spring.cache.redis.time-to-live=%2$ds

				@Cacheable(cacheNames = "query:%4$s", sync = true)
				""".formatted(key, TTL_SECONDS, String.join(", ", tables), String.join("+", tables));
		String rationale = String.format(Locale.ROOT,
				"%,d행을 읽어 %,d행만 돌려주는 쿼리입니다. 같은 조건으로 반복 호출되고 최대 %d초 늦은 값을 보여줘도 된다면 결과를 Redis에 캐시하는 편이 낫습니다. "
						+ "TTL %d초는 시작값이니 허용할 수 있는 지연에 맞춰 바꾸세요. 조건 값마다 키가 달라지므로 파라미터를 키에 포함해야 합니다.",
				current.getRowsExamined(), current.getRowsReturned(), TTL_SECONDS, TTL_SECONDS);
		String expected = String.format(Locale.ROOT,
				"캐시가 맞으면 호출마다 DB 시간 %.1fms와 %,d행 읽기가 사라집니다. 실제 효과는 적중률에 달려 있어 샌드박스로 검증하지 않습니다.",
				current.getExecTimeMs(), current.getRowsExamined());
		return Optional.of(new Draft("CACHE_RESULT", Type.CACHE, null, null, guide, rationale, expected, null));
	}

	private static String hash(String sql) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest, 0, 6);
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

}
