package com.querysentinel.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.querysentinel.common.ApiException;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class AccountServiceTests {

	private static final String PASSWORD = "long-password-1";

	private final AccountRepository accounts = mock();

	private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);

	private final AccountService service = new AccountService(accounts, encoder);

	@Test
	void restartDoesNotChangeAdminUnlessResetIsAsked() {
		Account admin = new Account("admin", "old", Role.ADMIN, false);
		admin.change(Role.VIEWER, false);
		when(accounts.count()).thenReturn(1L);
		when(accounts.findByUsername("admin")).thenReturn(Optional.of(admin));

		service.prepareAdmin(PASSWORD, false);
		assertThat(admin.getPasswordHash()).isEqualTo("old");

		service.prepareAdmin(PASSWORD, true);
		assertThat(encoder.matches(PASSWORD, admin.getPasswordHash())).isTrue();
		assertThat(admin.isActive()).isTrue();
		assertThat(admin.getRole()).isEqualTo(Role.ADMIN);
	}

	@Test
	void changedAccountEndsOlderSessions() {
		Account account = new Account("kim", "hash", Role.EDITOR, false);
		LoginUser session = new LoginUser(account);
		when(accounts.findByUsername("kim")).thenReturn(Optional.of(account));
		assertThat(service.current(session)).isPresent();
		account.changePassword("other", false);
		assertThat(service.current(session)).isEmpty();
	}

	@Test
	void ssoAccountIsFoundBySubjectAndNeverMergedByName() {
		Account local = new Account("kim", "hash", Role.ADMIN, false);
		when(accounts.findByUsername("kim")).thenReturn(Optional.of(local));
		when(accounts.save(any())).thenAnswer(call -> call.getArgument(0));

		Account created = service.ssoAccount("https://idp", "subject-1", "Kim", null);
		assertThat(created.getUsername()).isEqualTo("kim-2");
		assertThat(created.isPending()).isTrue();
		assertThat(created.getRole()).isEqualTo(Role.VIEWER);

		when(accounts.findBySsoIssuerAndSsoSubject("https://idp", "subject-1")).thenReturn(Optional.of(created));
		assertThat(service.ssoAccount("https://idp", "subject-1", "renamed", Role.EDITOR)).isSameAs(created);
	}

	@ParameterizedTest
	@CsvSource({ "김철수, sso-user", "<b>Lee</b>, bleeb", "--root, root", "'', sso-user" })
	void ssoNamesAreMadeSafe(String preferred, String expected) {
		when(accounts.save(any())).thenAnswer(call -> call.getArgument(0));
		assertThat(service.ssoAccount("https://idp", "s", preferred, Role.VIEWER).getUsername()).isEqualTo(expected);
	}

	@Test
	void ssoAccountCannotUseAPassword() {
		Account sso = Account.sso("lee", "https://idp", "s", Role.VIEWER, true);
		when(accounts.findByUsername("lee")).thenReturn(Optional.of(sso));
		when(accounts.findById(1L)).thenReturn(Optional.of(sso));
		assertThatThrownBy(() -> service.loadUserByUsername("lee")).isInstanceOf(UsernameNotFoundException.class);
		assertThatThrownBy(() -> service.resetPassword(1, PASSWORD)).isInstanceOf(ApiException.class);
		assertThatThrownBy(() -> service.changeOwnPassword("lee", "", PASSWORD)).isInstanceOf(ApiException.class);
	}

	@ParameterizedTest
	@ValueSource(strings = { "a", "김철수", "kim lee", "<b>", "-kim", "kim\nlee" })
	void rejectsUnsafeNames(String username) {
		assertThatThrownBy(() -> service.create(username, PASSWORD, Role.VIEWER)).isInstanceOf(ApiException.class);
		verify(accounts, never()).save(any());
	}

	@ParameterizedTest
	@ValueSource(strings = { "short", "someone@example.com", "가나다라마바사아자차카타파하가나다라마바사아자차카타파" })
	void rejectsWeakOrTooLongPasswords(String password) {
		assertThatThrownBy(() -> service.create("someone@example.com", password, Role.VIEWER))
			.isInstanceOf(ApiException.class);
	}

}
