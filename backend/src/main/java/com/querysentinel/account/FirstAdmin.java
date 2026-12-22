package com.querysentinel.account;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.QsProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** 계정이 하나도 없으면 QS_PASSWORD로 admin을 만든다. 그 뒤로 QS_PASSWORD는 쓰지 않는다. */
@Component
class FirstAdmin implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(FirstAdmin.class);

	private final AccountService accounts;

	private final String password;

	private final boolean reset;

	FirstAdmin(AccountService accounts, QsProperties properties,
			@Value("${querysentinel.reset-admin}") boolean reset) {
		this.accounts = accounts;
		this.password = properties.password();
		this.reset = reset;
	}

	@Override
	public void run(ApplicationArguments args) {
		try {
			accounts.prepareAdmin(password, reset);
		}
		catch (ApiException e) {
			throw new IllegalStateException("QS_PASSWORD로 관리자를 만들지 못했습니다. " + e.getMessage(), e);
		}
		if (reset) {
			log.warn("admin 비밀번호를 QS_PASSWORD로 되돌렸습니다. QS_RESET_ADMIN을 지우고 다시 시작하세요.");
		}
	}

}
