package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/** 보내는 쪽이 X-Forwarded-For를 지어내 주소별 로그인 제한을 피하지 못하는지 실제 Tomcat으로 확인한다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ForwardedHeaderTests {

	@DynamicPropertySource
	static void databases(DynamicPropertyRegistry registry) {
		MySqlContainers.register(registry);
	}

	@LocalServerPort
	int port;

	@Autowired
	JdbcClient jdbc;

	private final CookieManager cookies = new CookieManager();

	private final HttpClient client = HttpClient.newBuilder().cookieHandler(cookies).build();

	/** 실패 수는 다른 테스트와 함께 쓰는 도구 DB에 쌓인다 */
	@AfterEach
	void forgetFailures() {
		jdbc.sql("DELETE FROM login_failure").update();
	}

	@Test
	void forgedClientAddressDoesNotAvoidTheLimit() throws Exception {
		assertThat(loginWithDifferentAddresses()).contains(401, 429);
	}

	/** HTTPS를 끝내는 프록시 뒤에서 쿠키에 Secure가 붙는 것은 그대로다 */
	@Test
	void forwardedProtoStillMakesCookiesSecure() throws Exception {
		HttpRequest request = HttpRequest.newBuilder(url("/api/session")).header("X-Forwarded-Proto", "https").build();
		assertThat(client.send(request, HttpResponse.BodyHandlers.discarding()).headers().allValues("Set-Cookie"))
			.anyMatch(cookie -> cookie.startsWith("XSRF-TOKEN=") && cookie.contains("Secure"));
	}

	/** 프록시 뒤에서 켜면 사용자마다 따로 센다 */
	@Nested
	@TestPropertySource(properties = "QS_CLIENT_IP_HEADER=X-Forwarded-For")
	class BehindProxy {

		/** 바깥 인스턴스의 port는 다른 서버의 것이다 */
		@LocalServerPort
		void ownPort(int own) {
			port = own;
		}

		@Test
		void clientAddressFromProxyIsCountedSeparately() throws Exception {
			assertThat(loginWithDifferentAddresses()).containsOnly(401);
		}

	}

	private List<Integer> loginWithDifferentAddresses() throws Exception {
		client.send(HttpRequest.newBuilder(url("/api/session")).build(), HttpResponse.BodyHandlers.discarding());
		String token = cookies.getCookieStore().getCookies().stream().filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
			.map(HttpCookie::getValue).findFirst().orElseThrow();
		List<Integer> statuses = new ArrayList<>();
		// 한 주소에서 한 계정은 10번까지다. 분이 바뀌는 순간에 걸쳐도 25번이면 막힌다
		for (int i = 0; i < 25; i++) {
			HttpRequest request = HttpRequest.newBuilder(url("/api/login"))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.header("X-XSRF-TOKEN", token)
				.header("X-Forwarded-For", "203.0.113." + i)
				.POST(HttpRequest.BodyPublishers.ofString("username=forged-target&password=wrong"))
				.build();
			statuses.add(client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
		}
		return statuses;
	}

	private URI url(String path) {
		return URI.create("http://127.0.0.1:" + port + path);
	}

}
