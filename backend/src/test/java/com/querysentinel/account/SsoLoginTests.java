package com.querysentinel.account;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.querysentinel.common.QsProperties;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SsoLoginTests {

	@ParameterizedTest
	@ValueSource(strings = { "ADMIN", "OPERATOR", " ADMIN " })
	void managerRoleCannotBeGivenToNewSsoUsers(String role) {
		QsProperties properties = new QsProperties(null, null, null, null, null, null, null,
				new QsProperties.Sso("https://idp", "id", "secret", "sso", role), null);
		assertThatThrownBy(() -> new SsoLogin(mock(AccountService.class), properties))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("QS_SSO_DEFAULT_ROLE");
	}

}
