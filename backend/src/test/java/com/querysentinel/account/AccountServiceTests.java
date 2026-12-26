package com.querysentinel.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.querysentinel.common.ApiException;
import com.querysentinel.team.TeamService;
import java.util.Optional;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class AccountServiceTests {

	private static final String PASSWORD = "long-password-1";

	private static final LoginUser OPERATOR = new LoginUser(new Account(1, "admin", "hash", Role.OPERATOR, false));

	private final AccountRepository accounts = mock();

	private final TeamService teams = mock();

	private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);

	private final ApiTokens tokens = mock();

	private final AccountService service = new AccountService(accounts, encoder, teams, tokens);

	@Test
	void restartDoesNotChangeAdminUnlessResetIsAsked() {
		Account admin = new Account(1, "admin", "old", Role.OPERATOR, false);
		admin.change(1, Role.VIEWER, false);
		when(accounts.count()).thenReturn(1L);
		when(accounts.findByUsername("admin")).thenReturn(Optional.of(admin));

		service.prepareAdmin(PASSWORD, false);
		assertThat(admin.getPasswordHash()).isEqualTo("old");
		verify(tokens, never()).revokeIssuedBy("admin");

		service.prepareAdmin(PASSWORD, true);
		assertThat(encoder.matches(PASSWORD, admin.getPasswordHash())).isTrue();
		assertThat(admin.isActive()).isTrue();
		assertThat(admin.getRole()).isEqualTo(Role.OPERATOR);
		verify(tokens).revokeIssuedBy("admin");
	}

	@Test
	void changedAccountEndsOlderSessions() {
		Account account = new Account(1, "kim", "hash", Role.EDITOR, false);
		LoginUser session = new LoginUser(account);
		when(accounts.findByUsername("kim")).thenReturn(Optional.of(account));
		assertThat(service.current(session)).isPresent();
		account.changePassword("other", false);
		assertThat(service.current(session)).isEmpty();
	}

	@Test
	void ssoAccountIsFoundBySubjectAndNeverMergedByName() {
		Account local = new Account(1, "kim", "hash", Role.ADMIN, false);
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
		Account sso = Account.sso(1, "lee", "https://idp", "s", Role.VIEWER, true);
		when(accounts.findByUsername("lee")).thenReturn(Optional.of(sso));
		when(accounts.findById(1L)).thenReturn(Optional.of(sso));
		assertThatThrownBy(() -> service.loadUserByUsername("lee")).isInstanceOf(UsernameNotFoundException.class);
		assertThatThrownBy(() -> service.resetPassword(OPERATOR, 1, PASSWORD)).isInstanceOf(ApiException.class);
		assertThatThrownBy(() -> service.changeOwnPassword("lee", "", PASSWORD)).isInstanceOf(ApiException.class);
	}

	@ParameterizedTest
	@ValueSource(strings = { "a", "김철수", "kim lee", "<b>", "-kim", "kim\nlee" })
	void rejectsUnsafeNames(String username) {
		assertThatThrownBy(() -> service.create(OPERATOR, username, PASSWORD, Role.VIEWER, null)).isInstanceOf(ApiException.class);
		verify(accounts, never()).save(any());
	}

	@ParameterizedTest
	@ValueSource(strings = { "short", "someone@example.com", "가나다라마바사아자차카타파하가나다라마바사아자차카타파" })
	void rejectsWeakOrTooLongPasswords(String password) {
		assertThatThrownBy(() -> service.create(OPERATOR, "someone@example.com", password, Role.VIEWER, null))
			.isInstanceOf(ApiException.class);
	}

	@Test
	void movedAccountEndsOlderSessions() {
		Account account = new Account(1, "kim", "hash", Role.EDITOR, false);
		LoginUser session = new LoginUser(account);
		when(accounts.findByUsername("kim")).thenReturn(Optional.of(account));
		account.change(2, Role.EDITOR, true);
		assertThat(service.current(session)).isEmpty();
	}

	@Test
	void newSsoUserWaitsForApprovalWhenThereAreSeveralTeams() {
		when(accounts.save(any())).thenAnswer(call -> call.getArgument(0));
		when(teams.hasOnlyDefault()).thenReturn(true, false);
		assertThat(service.ssoAccount("https://idp", "a", "first", Role.EDITOR).isActive()).isTrue();
		assertThat(service.ssoAccount("https://idp", "b", "second", Role.EDITOR).isPending()).isTrue();
	}

	@Test
	void teamAdminCannotReachOperatorsOrOtherTeams() {
		LoginUser admin = new LoginUser(new Account(1, "boss", "hash", Role.ADMIN, false));
		when(accounts.findById(1L)).thenReturn(Optional.of(new Account(1, "admin", "hash", Role.OPERATOR, false)));
		when(accounts.findById(2L)).thenReturn(Optional.of(new Account(2, "lee", "hash", Role.VIEWER, false)));
		when(accounts.findById(3L)).thenReturn(Optional.of(new Account(1, "kim", "hash", Role.VIEWER, false)));

		assertStatus(403, () -> service.resetPassword(admin, 1, PASSWORD));
		assertStatus(403, () -> service.change(admin, 1, Role.VIEWER, false, null));
		assertStatus(404, () -> service.resetPassword(admin, 2, PASSWORD));
		assertStatus(404, () -> service.change(admin, 2, Role.VIEWER, true, 1L));
		assertStatus(403, () -> service.change(admin, 3, Role.OPERATOR, true, null));
		assertStatus(403, () -> service.change(admin, 3, Role.VIEWER, true, 2L));
		assertStatus(403, () -> service.create(admin, "new", PASSWORD, Role.OPERATOR, null));
		assertStatus(403, () -> service.create(admin, "new", PASSWORD, Role.VIEWER, 2L));
		assertThat(service.change(admin, 3, Role.EDITOR, true, null).getRole()).isEqualTo(Role.EDITOR);
	}

	private static void assertStatus(int status, ThrowingCallable call) {
		assertThatThrownBy(call).isInstanceOfSatisfying(ApiException.class,
				error -> assertThat(error.status().value()).isEqualTo(status));
	}

}
