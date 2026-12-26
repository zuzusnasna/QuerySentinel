package com.querysentinel;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.boot.SpringApplication;

/** 화면 E2E용 서버. 테스트와 같은 임시 MySQL 컨테이너를 쓰고, 컨테이너는 JVM이 끝나면 Testcontainers가 지운다. */
final class E2eServer {

	public static void main(String[] args) throws IOException {
		MySqlContainers.register((name, value) -> System.setProperty(name, String.valueOf(value.get())));
		System.setProperty("server.port", "8091");
		// 개발자의 .env가 있어도 외부로 알리거나 SSO, 정기 점검을 쓰지 않는다
		System.setProperty("querysentinel.schedule.check-cron", "-");
		System.setProperty("querysentinel.schedule.alert-webhook-url", "");
		System.setProperty("querysentinel.sso.issuer", "");
		// 화면 검사가 팀 DB를 연결하고 샘플 인덱스를 지웠다 되돌릴 때 읽는다
		Files.writeString(Files.createDirectories(Path.of("build")).resolve("e2e-sandbox.json"),
				"{\"host\":\"%s\",\"port\":%d,\"container\":\"%s\"}".formatted(MySqlContainers.sandboxHost(),
						MySqlContainers.sandboxPort(), MySqlContainers.sandboxContainerId()));
		SpringApplication.run(BackendApplication.class, args);
	}

}
