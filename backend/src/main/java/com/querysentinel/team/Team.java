package com.querysentinel.team;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** 데이터를 나누는 단위. 비밀번호와 웹훅 주소는 암호화한 값이다. */
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class Team {

	/** 서버 환경변수의 DB와 웹훅을 쓰는 팀 */
	static final long DEFAULT_ID = 1;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private String name;

	private String host;

	private Integer port;

	private String schemaName;

	private String targetUsername;

	private String targetPassword;

	private String sandboxUsername;

	private String sandboxPassword;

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
		this.host = settings.host();
		this.port = settings.port();
		this.schemaName = settings.schema();
		this.targetUsername = settings.targetUsername();
		this.targetPassword = targetPassword;
		this.sandboxUsername = settings.sandboxUsername();
		this.sandboxPassword = sandboxPassword;
		this.connectionVersion++;
	}

	void alertTo(String alertWebhook) {
		this.alertWebhook = alertWebhook;
	}

}
