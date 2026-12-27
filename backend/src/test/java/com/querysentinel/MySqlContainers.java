package com.querysentinel;

import java.nio.file.Path;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.MountableFile;

/** 도구 DB와 샌드박스 DB. 샌드박스는 저장소의 초기화 스크립트와 샘플 데이터를 그대로 쓴다. */
final class MySqlContainers {

	static final String PASSWORD = "test-password-1";

	// 캐시된 스프링 컨텍스트마다 연결 풀을 쥐고 있어 기본 151개로는 전체 테스트에서 모자란다
	private static final MySQLContainer TOOL = new MySQLContainer("mysql:8.4").withDatabaseName("querysentinel")
		.withCommand("--max-connections=500");

	private static final GenericContainer<?> SANDBOX = new GenericContainer<>("mysql:8.4").withExposedPorts(3306)
		.withEnv("MYSQL_ROOT_PASSWORD", "root")
		.withEnv("MYSQL_DATABASE", "sample")
		.withEnv("TARGET_MYSQL_PASSWORD", "target'pw")
		.withEnv("SANDBOX_MYSQL_PASSWORD", "sandbox")
		.withCopyFileToContainer(MountableFile.forHostPath(Path.of("../docker/sandbox-init")),
				"/docker-entrypoint-initdb.d")
		.withCopyFileToContainer(MountableFile.forHostPath(Path.of("../sample-app")), "/sample-app")
		.waitingFor(Wait.forLogMessage(".*ready for connections.*port: 3306 .*", 1));

	static {
		Startables.deepStart(TOOL, SANDBOX).join();
	}

	private MySqlContainers() {
	}

	static DataSourceProperties tool() {
		DataSourceProperties properties = new DataSourceProperties();
		properties.setUrl(TOOL.getJdbcUrl());
		properties.setUsername(TOOL.getUsername());
		properties.setPassword(TOOL.getPassword());
		return properties;
	}

	static String sandboxHost() {
		return SANDBOX.getHost();
	}

	static int sandboxPort() {
		return SANDBOX.getMappedPort(3306);
	}

	static String sandboxContainerId() {
		return SANDBOX.getContainerId();
	}

	static void register(DynamicPropertyRegistry registry) {
		String sandboxUrl = "jdbc:mysql://" + SANDBOX.getHost() + ":" + SANDBOX.getMappedPort(3306);
		registry.add("querysentinel.password", () -> PASSWORD);
		registry.add("querysentinel.secret-key", () -> "test-secret-key-of-at-least-32-characters");
		registry.add("querysentinel.llm.enabled", () -> false);
		registry.add("spring.datasource.url", TOOL::getJdbcUrl);
		registry.add("spring.datasource.username", TOOL::getUsername);
		registry.add("spring.datasource.password", TOOL::getPassword);
		registry.add("querysentinel.target.url", () -> sandboxUrl + "/sample");
		registry.add("querysentinel.target.password", () -> "target'pw");
		registry.add("querysentinel.sandbox.url", () -> sandboxUrl + "/");
		registry.add("querysentinel.sandbox.password", () -> "sandbox");
	}

	/** sample-app의 drop-index, restore-index 스크립트를 실제 사용법대로 실행한다. */
	static void applySampleScript(String name) throws Exception {
		exec("sh", "/sample-app/apply.sh", name);
	}

	static String rootSql(String sql) throws Exception {
		return exec("sh", "-c", "MYSQL_PWD=root mysql -uroot -N -e \"$0\"", sql).strip();
	}

	private static String exec(String... command) throws Exception {
		var result = SANDBOX.execInContainer(command);
		if (result.getExitCode() != 0) {
			throw new IllegalStateException(result.getStderr());
		}
		return result.getStdout();
	}

}
