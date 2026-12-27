package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.querysentinel.account.AccountService;
import com.querysentinel.account.LoginUser;
import com.querysentinel.audit.AuditLog;
import java.net.URI;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/** 인가 규칙은 디코딩한 경로로 판단한다. 필터도 같은 눈으로 보지 않으면 글자 하나를 %로 써서 빠져나간다. */
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class SecurityHardeningTests {

	@DynamicPropertySource
	static void databases(DynamicPropertyRegistry registry) {
		MySqlContainers.register(registry);
	}

	@Autowired
	MockMvc mvc;

	@Autowired
	AccountService accounts;

	@Autowired
	AuditLog audit;

	@Autowired
	JdbcClient jdbc;

	@AfterEach
	void restore() {
		jdbc.sql("UPDATE account SET active = 1, must_change_password = 0 WHERE username = 'admin'").update();
		jdbc.sql("DELETE FROM login_failure").update();
	}

	@Test
	void stoppedAccountCannotContinueThroughEncodedPath() throws Exception {
		LoginUser session = accounts.loadUserByUsername("admin");
		assertThat(status("GET", "/%61pi/queries", session)).isEqualTo(200);
		jdbc.sql("UPDATE account SET active = 0 WHERE username = 'admin'").update();

		assertThat(status("GET", "/%61pi/queries", session)).isEqualTo(401);
	}

	@Test
	void temporaryPasswordCannotBeSkippedThroughEncodedPath() throws Exception {
		LoginUser session = accounts.loadUserByUsername("admin");
		jdbc.sql("UPDATE account SET must_change_password = 1 WHERE username = 'admin'").update();

		assertThat(status("GET", "/%61pi/queries", session)).isEqualTo(403);
	}

	@Test
	void requestThroughEncodedPathIsStillRecorded() throws Exception {
		long before = records();

		status("DELETE", "/%61pi/queries/987654321", accounts.loadUserByUsername("admin"));

		assertThat(records()).isEqualTo(before + 1);
	}

	@Test
	void encodedLoginPathIsRateLimitedToo() throws Exception {
		int last = 0;
		for (int attempt = 0; attempt < 11; attempt++) {
			last = mvc.perform(MockMvcRequestBuilders.post(URI.create("/api/%6Cogin"))
					.param("username", "admin")
					.param("password", "wrong-password-" + attempt)
					.with(csrf()))
				.andReturn()
				.getResponse()
				.getStatus();
		}

		assertThat(last).isEqualTo(429);
	}

	/** 도구 DB의 기록을 고치거나 지워도 대조할 수 있게, 같은 내용을 서버 로그로도 내보낸다. */
	@Test
	void auditRecordIsCopiedToTheLogOnOneLine(CapturedOutput output) {
		audit.record(1L, "admin", "POST /api/x", "이름\r\n2026-01-01 audit 지어낸 줄", 201, "10.0.0.1");

		assertThat(output.getOut().lines().filter(line -> line.contains("querysentinel.audit")))
			.singleElement()
			.asString()
			.contains("admin", "POST /api/x", "201", "10.0.0.1", "지어낸 줄");
	}

	private long records() {
		return jdbc.sql("SELECT COUNT(*) FROM audit_log").query(Long.class).single();
	}

	private int status(String method, String path, LoginUser session) throws Exception {
		return mvc
			.perform(MockMvcRequestBuilders.request(HttpMethod.valueOf(method), URI.create(path))
				.contentType(MediaType.APPLICATION_JSON)
				.with(user(session))
				.with(csrf()))
			.andReturn()
			.getResponse()
			.getStatus();
	}

}
