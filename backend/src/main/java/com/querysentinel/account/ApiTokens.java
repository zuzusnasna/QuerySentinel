package com.querysentinel.account;

import com.querysentinel.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

/**
 * 팀의 API 토큰. 토큰은 발급할 때 한 번만 돌려주고 해시만 저장한다. 발급한 계정이 지금도 그 팀의 토큰을 만들 수 있어야
 * 쓸 수 있다. 쓰는 때마다 확인하므로, 계정을 되돌리면 토큰도 다시 쓸 수 있다.
 */
@Service
public class ApiTokens {

	/** @param expiresAt 무기한이면 null */
	record Entry(long id, String name, String createdBy, LocalDateTime createdAt, LocalDateTime revokedAt,
			LocalDateTime expiresAt, boolean issuerAllowed) {
	}

	record Issued(long id, String token, LocalDateTime expiresAt) {
	}

	/** 토큰 값으로 찾은 것. 쓸 수 없는 토큰이면 problem에 그 이유가 있다. */
	record Found(long id, long teamId, String name, String problem) {

		TokenUser user() {
			return new TokenUser(id, name, teamId);
		}

	}

	/** 발급한 계정 a가 토큰 t를 지금도 만들 수 있는지. 관리 권한은 자기 팀만, 운영 권한은 모든 팀이다 */
	private static final String ISSUER_ALLOWED = "(a.active = 1 AND (a.role = 'OPERATOR' OR (a.role = 'ADMIN' AND a.team_id = t.team_id)))";

	private static final String PREFIX = "qs_";

	private static final int RANDOM_BYTES = 32;

	private final SecureRandom random = new SecureRandom();

	private final JdbcClient jdbc;

	ApiTokens(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** @param lifetime 무기한이면 null */
	Issued issue(long teamId, String name, String createdBy, Duration lifetime) {
		byte[] bytes = new byte[RANDOM_BYTES];
		random.nextBytes(bytes);
		String token = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		KeyHolder key = new GeneratedKeyHolder();
		LocalDateTime now = LocalDateTime.now();
		LocalDateTime expiresAt = lifetime == null ? null : now.plus(lifetime);
		jdbc.sql("""
				INSERT INTO api_token (team_id, name, token_hash, created_by, created_at, expires_at)
				VALUES (?, ?, ?, ?, ?, ?)""").params(teamId, name, hash(token), createdBy, now, expiresAt).update(key);
		return new Issued(key.getKey().longValue(), token, expiresAt);
	}

	List<Entry> list(long teamId) {
		return jdbc.sql("""
				SELECT t.id, t.name, t.created_by, t.created_at, t.revoked_at, t.expires_at, %s AS issuer_allowed
				FROM api_token t JOIN account a ON a.username = t.created_by
				WHERE t.team_id = ? ORDER BY t.id DESC""".formatted(ISSUER_ALLOWED))
			.param(teamId)
			.query(Entry.class)
			.list();
	}

	/** @return 폐기한 토큰의 이름. 다른 팀의 토큰은 없는 것으로 본다 */
	String revoke(long teamId, long id) {
		String name = jdbc.sql("SELECT name FROM api_token WHERE id = ? AND team_id = ?")
			.params(id, teamId)
			.query(String.class)
			.optional()
			.orElseThrow(() -> ApiException.notFound("토큰을 찾을 수 없습니다: " + id));
		jdbc.sql("UPDATE api_token SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL")
			.params(LocalDateTime.now(), id)
			.update();
		return name;
	}

	/** @return 이번에 폐기한 수 */
	int revokeIssuedBy(String username) {
		return jdbc.sql("UPDATE api_token SET revoked_at = ? WHERE created_by = ? AND revoked_at IS NULL")
			.params(LocalDateTime.now(), username)
			.update();
	}

	Optional<Found> find(String token) {
		return jdbc.sql("""
				SELECT t.id, t.team_id, t.name,
				  CASE WHEN t.revoked_at IS NOT NULL THEN '폐기한 토큰'
				       WHEN t.expires_at <= ? THEN '만료된 토큰'
				       WHEN NOT %s THEN '발급한 계정의 권한 없음'
				  END AS problem
				FROM api_token t JOIN account a ON a.username = t.created_by
				WHERE t.token_hash = ?""".formatted(ISSUER_ALLOWED))
			.params(LocalDateTime.now(), hash(token))
			.query(Found.class)
			.optional();
	}

	/** 토큰은 256비트 난수라 비밀번호처럼 느린 해시를 쓰지 않아도 되돌릴 수 없다. */
	private static String hash(String token) {
		try {
			return HexFormat.of()
				.formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

}
