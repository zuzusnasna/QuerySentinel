package com.querysentinel.team;

import com.querysentinel.common.Engine;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** 데이터를 나누는 단위. 비밀번호와 웹훅 주소는 암호화한 값이다. */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class Team {

	/** 처음부터 있는 팀. 웹훅은 서버 환경변수로 정하고, DB는 환경변수에 없으면 화면에서 연결한다 */
	static final long DEFAULT_ID = 1;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private String name;

	/** null이면 MySQL */
	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	private Engine engine;

	private String databaseName;

	private String host;

	private Integer port;

	private String schemaName;

	private String targetUsername;

	private String targetPassword;

	private String sandboxUsername;

	private String sandboxPassword;

	private boolean insecureTransport;

	private int connectionVersion;

	private String alertWebhook;

	private LocalDateTime createdAt = LocalDateTime.now();

	Team(String name) {
		this.name = name;
	}

	boolean isDefault() {
		return id == DEFAULT_ID;
	}

	void rename(String name) {
		this.name = name;
	}

	void connect(ConnectionSettings settings, String targetPassword, String sandboxPassword) {
		this.engine = settings.engine();
		this.databaseName = settings.database();
		this.host = settings.host();
		this.port = settings.port();
		this.schemaName = settings.schema();
		this.targetUsername = settings.targetUsername();
		this.targetPassword = targetPassword;
		this.sandboxUsername = settings.sandboxUsername();
		this.sandboxPassword = sandboxPassword;
		this.insecureTransport = settings.insecureTransport();
		this.connectionVersion++;
	}

	void alertTo(String alertWebhook) {
		this.alertWebhook = alertWebhook;
	}

}
