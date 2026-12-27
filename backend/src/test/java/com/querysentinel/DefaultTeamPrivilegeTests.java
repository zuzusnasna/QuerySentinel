package com.querysentinel;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.querysentinel.common.ApiException;
import com.querysentinel.team.TeamDatabases;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 환경변수로 정한 DB도 화면에서 연결한 DB처럼, 쓸 수 있는 계정이면 쓰지 않는다. */
@SpringBootTest
class DefaultTeamPrivilegeTests {

	@DynamicPropertySource
	static void databases(DynamicPropertyRegistry registry) {
		MySqlContainers.register(registry);
		registry.add("querysentinel.target.username", () -> "root");
		registry.add("querysentinel.target.password", () -> "root");
	}

	@Autowired
	TeamDatabases databases;

	@Test
	void writableTargetAccountIsRefused() {
		assertThatThrownBy(() -> databases.of(1)).isInstanceOf(ApiException.class)
			.hasMessageContaining("대상 계정의 권한이 과합니다");
	}

}
