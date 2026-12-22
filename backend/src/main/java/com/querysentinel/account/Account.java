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

	private String username;

	private String passwordHash;

	@Enumerated(EnumType.STRING)
	private Role role;

	private boolean active = true;

	/** 다른 사람이 정해 준 비밀번호라서, 바꾸기 전에는 다른 일을 할 수 없는지 */
	private boolean mustChangePassword;

	private int sessionVersion;

	private LocalDateTime createdAt = LocalDateTime.now();

	private LocalDateTime lastLoginAt;

	Account(String username, String passwordHash, Role role, boolean mustChangePassword) {
		this.username = username;
		this.passwordHash = passwordHash;
		this.role = role;
		this.mustChangePassword = mustChangePassword;
	}

	void changePassword(String passwordHash, boolean mustChangePassword) {
		this.passwordHash = passwordHash;
		this.mustChangePassword = mustChangePassword;
		this.sessionVersion++;
	}

	void change(Role role, boolean active) {
		this.role = role;
		this.active = active;
		this.sessionVersion++;
	}

	void loggedIn() {
		this.lastLoginAt = LocalDateTime.now();
	}

}
