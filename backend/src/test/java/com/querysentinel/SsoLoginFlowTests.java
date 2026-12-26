package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.CookieManager;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 가짜 OpenID Connect 서버를 띄우고, 실제 HTTP로 로그인 버튼부터 콜백까지 따라간다. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@TestMethodOrder(OrderAnnotation.class)
class SsoLoginFlowTests {

	private static final String CLIENT = "qs-client";

	private static final String SECRET = "qs-client-secret";

	private static final RSAKey KEY = key();

	private static final HttpServer IDP = idp();

	private static final String ISSUER = "http://localhost:" + IDP.getAddress().getPort();

	private static volatile boolean down = true;

	private static volatile String idToken;

	private static volatile String tokenRequest;

	@DynamicPropertySource
	static void properties(DynamicPropertyRegistry registry) {
		MySqlContainers.register(registry);
		registry.add("querysentinel.sso.issuer", () -> ISSUER);
		registry.add("querysentinel.sso.client-id", () -> CLIENT);
		registry.add("querysentinel.sso.client-secret", () -> SECRET);
		registry.add("querysentinel.sso.default-role", () -> "");
		registry.add("querysentinel.schedule.base-url", () -> "http://localhost:5173/");
	}

	@LocalServerPort
	int port;

	@Autowired
	JdbcClient jdbc;

	/** 도구 DB를 다른 테스트와 같이 쓰므로 만든 계정을 남기지 않는다. */
	@AfterEach
	void removeSsoAccounts() {
		jdbc.sql("DELETE FROM account WHERE sso_issuer = ?").param(ISSUER).update();
		jdbc.sql("DELETE FROM audit_log WHERE username IN ('sso-park', '(SSO)')").update();
	}

	/** SSO 서버에 닿지 않았다가 살아나고, 새 사람이 승인을 거쳐 로그인한 뒤 중지되는 한 흐름 */
	@Test
	@Order(1)
	void unreachableThenPendingThenApprovedThenDisabled() throws Exception {
		Browser browser = new Browser();
		assertThat(browser.location("/api/sso")).isEqualTo("/?sso=unavailable");
		down = false;

		assertThat(browser.signIn("sso-park", Token.GOOD)).isEqualTo("/?sso=pending");
		assertThat(browser.session()).contains("\"authenticated\":false");
		assertThat(tokenRequest).contains("grant_type=authorization_code", "code=the-code",
				"redirect_uri=http%3A%2F%2Flocalhost%3A5173%2Fapi%2Fsso%2Fcallback");

		assertThat(jdbc.sql("UPDATE account SET active = 1 WHERE sso_subject = 'sso-park'").update()).isEqualTo(1);
		String before = browser.sessionCookie();
		assertThat(browser.signIn("sso-park", Token.GOOD)).isEqualTo("/");
		assertThat(browser.sessionCookie()).isNotEqualTo(before);
		assertThat(browser.session()).contains("\"authenticated\":true", "\"username\":\"sso-park\"", "\"role\":\"VIEWER\"",
				"\"sso\":true");
		assertThat(browser.get("/api/queries").statusCode()).isEqualTo(200);

		jdbc.sql("UPDATE account SET active = 0 WHERE sso_subject = 'sso-park'").update();
		assertThat(browser.get("/api/queries").statusCode()).isEqualTo(401);
		assertThat(browser.signIn("sso-park", Token.GOOD)).isEqualTo("/?sso=disabled");

		assertThat(jdbc.sql("SELECT CONCAT(action, ' ', status, ' ', COALESCE(detail, '')) FROM audit_log "
				+ "WHERE username IN ('sso-park', '(SSO)')").query(String.class).list())
			.contains("GET /api/sso/callback 204 ", "GET /api/sso/callback 401 pending", "GET /api/sso/callback 401 disabled");
	}

	@Test
	@Order(2)
	void forgedResponsesDoNotLogIn() throws Exception {
		down = false;
		for (Token forged : Token.values()) {
			if (forged == Token.GOOD) {
				continue;
			}
			Browser browser = new Browser();
			assertThat(browser.signIn("sso-mallory", forged)).as(forged.name()).isEqualTo("/?sso=failed");
			assertThat(browser.session()).as(forged.name()).contains("\"authenticated\":false");
		}
		Browser browser = new Browser();
		browser.startLogin();
		assertThat(browser.location("/api/sso/callback?code=the-code&state=not-the-state")).isEqualTo("/?sso=failed");
		// 로그인을 시작하지 않은 브라우저로 콜백만 여는 경우
		assertThat(new Browser().location("/api/sso/callback?code=the-code&state=x")).isEqualTo("/?sso=failed");
		assertThat(jdbc.sql("SELECT COUNT(*) FROM account WHERE sso_subject = 'sso-mallory'").query(Long.class).single())
			.isZero();
	}

	private enum Token {

		GOOD, WRONG_SIGNATURE, WRONG_ISSUER, WRONG_AUDIENCE, EXPIRED, WRONG_NONCE

	}

	private class Browser {

		private final CookieManager cookies = new CookieManager();

		private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

		HttpResponse<String> get(String path) throws Exception {
			return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
					BodyHandlers.ofString());
		}

		String location(String path) throws Exception {
			HttpResponse<String> response = get(path);
			assertThat(response.statusCode()).as(path).isEqualTo(302);
			return response.headers().firstValue("Location").orElseThrow();
		}

		String session() throws Exception {
			return get("/api/session").body();
		}

		String sessionCookie() {
			return cookies.getCookieStore()
				.getCookies()
				.stream()
				.filter(cookie -> cookie.getName().equals("SESSION"))
				.findFirst()
				.orElseThrow()
				.getValue();
		}

		/** 로그인 버튼을 눌러 SSO 서버로 보내지는 주소까지 간다. */
		Map<String, String> startLogin() throws Exception {
			URI authorize = URI.create(location(location("/api/sso")));
			assertThat(authorize.toString()).startsWith(ISSUER + "/authorize?");
			return Arrays.stream(authorize.getRawQuery().split("&"))
				.map(pair -> pair.split("=", 2))
				.collect(Collectors.toMap(pair -> pair[0], pair -> URLDecoder.decode(pair[1], StandardCharsets.UTF_8)));
		}

		/** @return 콜백이 보내는 화면 주소 */
		String signIn(String subject, Token kind) throws Exception {
			Map<String, String> request = startLogin();
			assertThat(request).containsEntry("response_type", "code")
				.containsEntry("client_id", CLIENT)
				.containsEntry("redirect_uri", "http://localhost:5173/api/sso/callback")
				.containsKeys("state", "nonce");
			idToken = sign(subject, request.get("nonce"), kind);
			return location("/api/sso/callback?code=the-code&state="
					+ java.net.URLEncoder.encode(request.get("state"), StandardCharsets.UTF_8));
		}

	}

	private static String sign(String subject, String nonce, Token kind) throws Exception {
		Instant now = Instant.now();
		JWTClaimsSet claims = new JWTClaimsSet.Builder()
			.issuer(kind == Token.WRONG_ISSUER ? "http://localhost:1" : ISSUER)
			.subject(subject)
			.audience(kind == Token.WRONG_AUDIENCE ? "someone-else" : CLIENT)
			.issueTime(Date.from(now.minusSeconds(kind == Token.EXPIRED ? 7200 : 0)))
			.expirationTime(Date.from(now.plusSeconds(kind == Token.EXPIRED ? -3600 : 300)))
			.claim("nonce", kind == Token.WRONG_NONCE ? "another-nonce" : nonce)
			.claim("preferred_username", subject)
			.build();
		SignedJWT token = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims);
		token.sign(new RSASSASigner(kind == Token.WRONG_SIGNATURE ? key() : KEY));
		return token.serialize();
	}

	private static RSAKey key() {
		try {
			return new RSAKeyGenerator(2048).keyID("test-key").generate();
		}
		catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	private static HttpServer idp() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
			server.createContext("/.well-known/openid-configuration", exchange -> {
				String issuer = "http://localhost:" + server.getAddress().getPort();
				reply(exchange, down ? 503 : 200, """
						{"issuer":"%1$s","authorization_endpoint":"%1$s/authorize","token_endpoint":"%1$s/token",
						"jwks_uri":"%1$s/jwks","response_types_supported":["code"],"subject_types_supported":["public"],
						"id_token_signing_alg_values_supported":["RS256"]}""".formatted(issuer));
			});
			server.createContext("/jwks", exchange -> reply(exchange, 200, new JWKSet(KEY.toPublicJWK()).toString()));
			server.createContext("/token", exchange -> {
				String basic = "Basic " + Base64.getEncoder()
					.encodeToString((CLIENT + ":" + SECRET).getBytes(StandardCharsets.UTF_8));
				tokenRequest = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
				if (!basic.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
					reply(exchange, 401, "{\"error\":\"invalid_client\"}");
					return;
				}
				reply(exchange, 200, "{\"access_token\":\"a\",\"token_type\":\"Bearer\",\"expires_in\":60,\"id_token\":\""
						+ idToken + "\"}");
			});
			server.start();
			return server;
		}
		catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	private static void reply(HttpExchange exchange, int status, String json) throws IOException {
		byte[] body = json.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json");
		exchange.sendResponseHeaders(status, body.length);
		exchange.getResponseBody().write(body);
		exchange.close();
	}

}
