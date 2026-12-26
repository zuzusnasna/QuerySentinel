package com.querysentinel.account;

import com.querysentinel.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;

/** 팀의 API 토큰. 토큰은 발급할 때 한 번만 돌려주고 해시만 저장한다. */
@Service
public class ApiTokens {

	record Entry(long id, String name, String createdBy, LocalDateTime createdAt, LocalDateTime revokedAt) {
	}

	record Issued(long id, String token) {
	}

	/** 토큰 값으로 찾은 것. 폐기한 토큰이면 revoked */
	record Found(long id, long teamId, String name, boolean revoked) {

		TokenUser user() {
			return new TokenUser(id, name, teamId);
		}

	}

	private static final String PREFIX = "qs_";

	private static final int RANDOM_BYTES = 32;

	private final SecureRandom random = new SecureRandom();

	private final JdbcClient jdbc;

	ApiTokens(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	Issued issue(long teamId, String name, String createdBy) {
		byte[] bytes = new byte[RANDOM_BYTES];
		random.nextBytes(bytes);
		String token = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		KeyHolder key = new GeneratedKeyHolder();
		jdbc.sql("INSERT INTO api_token (team_id, name, token_hash, created_by, created_at) VALUES (?, ?, ?, ?, ?)")
			.params(teamId, name, hash(token), createdBy, LocalDateTime.now())
			.update(key);
		return new Issued(key.getKey().longValue(), token);
	}

	List<Entry> list(long teamId) {
		return jdbc.sql("""
				SELECT id, name, created_by, created_at, revoked_at FROM api_token
				WHERE team_id = ? ORDER BY id DESC""").param(teamId).query(Entry.class).list();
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

	Optional<Found> find(String token) {
		return jdbc.sql("""
				SELECT id, team_id, name, revoked_at IS NOT NULL AS revoked FROM api_token
				WHERE token_hash = ?""").param(hash(token)).query(Found.class).optional();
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
