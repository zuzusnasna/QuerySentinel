package com.querysentinel.team;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.common.Engine;
import org.junit.jupiter.api.Test;

/** 컨테이너 테스트를 건너뛰는 CI에서도 전송 보안의 기본값을 지킨다. */
class ConnectionSettingsTests {

	private static ConnectionSettings settings(Engine engine, Boolean insecure) {
		return new ConnectionSettings(engine, "db1", "db.example.com", 2484, "shop", "r", "pw", "b", "pw", insecure);
	}

	@Test
	void certificatesAreVerifiedByDefault() {
		assertThat(settings(Engine.SQLSERVER, null).url()).contains("encrypt=true;trustServerCertificate=false");
		assertThat(settings(Engine.ORACLE, null).url()).startsWith("jdbc:oracle:thin:@tcps://")
			.contains("ssl_server_dn_match=true");
	}

	@Test
	void mysqlVerifiesCertificateAndHostNameUnlessRelaxed() {
		assertThat(settings(Engine.MYSQL, null).url()).contains("sslMode=VERIFY_IDENTITY");
		assertThat(settings(Engine.MYSQL, true).url()).contains("sslMode=PREFERRED");
		assertThat(settings(Engine.MYSQL, true).toString()).contains("전송 보안 완화");
	}

	@Test
	void relaxingIsAnExplicitChoiceAndIsRecorded() {
		assertThat(settings(Engine.SQLSERVER, true).url()).contains("encrypt=true;trustServerCertificate=true");
		assertThat(settings(Engine.ORACLE, true).url()).startsWith("jdbc:oracle:thin:@//");
		assertThat(settings(Engine.ORACLE, true).toString()).contains("전송 보안 완화");
		assertThat(settings(Engine.POSTGRES, true).insecureTransport()).isFalse();
	}

}
