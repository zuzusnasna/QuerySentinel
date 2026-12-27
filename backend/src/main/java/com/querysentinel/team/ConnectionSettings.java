package com.querysentinel.team;

import com.querysentinel.common.Engine;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 팀이 감시할 MySQL이나 PostgreSQL. 대상과 샌드박스는 같은 인스턴스여야 하므로 주소는 하나다. JDBC 주소를 그대로 받으면 위험한 접속
 * 옵션을 넣을 수 있어 호스트와 포트만 받는다.
 * @param engine 적지 않으면 MySQL
 * @param database PostgreSQL의 데이터베이스 이름. MySQL은 스키마가 데이터베이스라 쓰지 않는다
 * @param insecureTransport MySQL·SQL Server는 서버 인증서를 확인하지 않고, Oracle은 암호화하지 않는다. 시험용이며 적지 않으면 false
 */
record ConnectionSettings(Engine engine,
		@Pattern(regexp = "[A-Za-z0-9_$-]{1,63}", message = "데이터베이스 이름에 쓸 수 없는 글자가 있습니다") String database,
		@NotNull @Size(max = 255) @Pattern(regexp = "[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?",
				message = "호스트 이름이나 IPv4 주소만 쓸 수 있습니다") String host,
		@NotNull @Min(1) @Max(65535) Integer port,
		@NotNull @Pattern(regexp = "(?i)(?!(mysql|sys|information_schema|performance_schema|pg_.*|sandbox_.*)$)[a-z0-9_$-]{1,64}",
				message = "감시할 스키마 이름을 쓰세요. 시스템 스키마와 sandbox_로 시작하는 이름은 쓸 수 없습니다") String schema,
		@NotBlank @Size(max = 63) String targetUsername, @NotBlank @Size(max = 200) String targetPassword,
		@NotBlank @Size(max = 63) String sandboxUsername, @NotBlank @Size(max = 200) String sandboxPassword,
		Boolean insecureTransport) {

	ConnectionSettings {
		engine = engine == null ? Engine.MYSQL : engine;
		database = engine.isMysql() ? null : database;
		insecureTransport = engine != Engine.POSTGRES && Boolean.TRUE.equals(insecureTransport);
	}

	@AssertTrue(message = "PostgreSQL, SQL Server, Oracle은 데이터베이스(Oracle은 서비스) 이름이 필요합니다")
	boolean isDatabaseGiven() {
		return engine.isMysql() || database != null;
	}

	String url() {
		if (engine == Engine.POSTGRES) {
			return "jdbc:postgresql://" + host + ":" + port + "/" + database + "?connectTimeout=5&ApplicationName=QuerySentinel";
		}
		if (engine == Engine.SQLSERVER) {
			// 인증서와 호스트 이름은 JVM의 신뢰 저장소로 확인한다
			return "jdbc:sqlserver://" + host + ":" + port + ";databaseName=" + database
					+ ";encrypt=true;trustServerCertificate=" + insecureTransport + ";loginTimeout=5;applicationName=QuerySentinel";
		}
		if (engine == Engine.ORACLE) {
			String address = host + ":" + port + "/" + database + "?oracle.net.CONNECT_TIMEOUT=5000";
			return insecureTransport ? "jdbc:oracle:thin:@//" + address
					: "jdbc:oracle:thin:@tcps://" + address + "&ssl_server_dn_match=true";
		}
		// 인증서와 호스트 이름은 JVM의 신뢰 저장소로 확인한다. PREFERRED는 드라이버 기본값으로, 확인 없이 되면 암호화한다
		return "jdbc:mysql://" + host + ":" + port
				+ "/?serverTimezone=Asia/Seoul&characterEncoding=UTF-8&connectTimeout=5000&allowLoadLocalInfile=false&sslMode="
				+ (insecureTransport ? "PREFERRED" : "VERIFY_IDENTITY");
	}

	/** 비밀번호가 로그에 남지 않게 한다. */
	@Override
	public String toString() {
		// 감사 기록에 남는다
		return host + ":" + port + "/" + (database == null ? "" : database + "/") + schema
				+ (insecureTransport ? " (전송 보안 완화)" : "");
	}

}
