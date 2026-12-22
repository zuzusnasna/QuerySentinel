package com.querysentinel.account;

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

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class Account {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long teamId;

	private String username;

	/** SSO 계정이면 null */
	private String passwordHash;

	private String ssoIssuer;

	private String ssoSubject;

	@Enumerated(EnumType.STRING)
	private Role role;

	private boolean active = true;

	/** 다른 사람이 정해 준 비밀번호라서, 바꾸기 전에는 다른 일을 할 수 없는지 */
	private boolean mustChangePassword;

	private int sessionVersion;

	private LocalDateTime createdAt = LocalDateTime.now();

	private LocalDateTime lastLoginAt;

	Account(long teamId, String username, String passwordHash, Role role, boolean mustChangePassword) {
		this.teamId = teamId;
		this.username = username;
		this.passwordHash = passwordHash;
		this.role = role;
		this.mustChangePassword = mustChangePassword;
	}

	static Account sso(long teamId, String username, String issuer, String subject, Role role, boolean active) {
		Account account = new Account(teamId, username, null, role, false);
		account.ssoIssuer = issuer;
		account.ssoSubject = subject;
		account.active = active;
		return account;
	}

	boolean isSso() {
		return ssoSubject != null;
	}

	/** 처음 SSO로 들어와 관리자의 승인을 기다리는지 */
	boolean isPending() {
		return isSso() && !active && lastLoginAt == null && sessionVersion == 0;
	}

	void changePassword(String passwordHash, boolean mustChangePassword) {
		this.passwordHash = passwordHash;
		this.mustChangePassword = mustChangePassword;
		this.sessionVersion++;
	}

	void change(long teamId, Role role, boolean active) {
		this.teamId = teamId;
		this.role = role;
		this.active = active;
		this.sessionVersion++;
	}

	void loggedIn() {
		this.lastLoginAt = LocalDateTime.now();
	}

}
