package com.querysentinel.account;

import com.querysentinel.common.ApiException;
import com.querysentinel.team.TeamService;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 계정은 지우지 않고 사용을 중지한다. 작업 기록의 이름이 다른 사람을 가리키지 않게 하기 위해서다. */
@Service
public class AccountService implements UserDetailsService {

	static final String FIRST_ADMIN = "admin";

	private static final Pattern USERNAME = Pattern.compile("[a-z0-9][a-z0-9._@+-]{1,49}");

	private static final int PAGE = 50;

	private static final int MIN_PASSWORD_LENGTH = 12;

	/** BCrypt가 받는 최대 길이 */
	private static final int MAX_PASSWORD_BYTES = 72;

	private final AccountRepository accounts;

	private final PasswordEncoder encoder;

	private final TeamService teams;

	private final ApiTokens tokens;

	AccountService(AccountRepository accounts, PasswordEncoder encoder, TeamService teams, ApiTokens tokens) {
		this.tokens = tokens;
		this.teams = teams;
		this.accounts = accounts;
		this.encoder = encoder;
	}

	/** 처음 띄울 때 관리자를 만든다. reset이면 이미 있는 admin을 다시 쓸 수 있게 되돌린다. */
	@Transactional
	void prepareAdmin(String password, boolean reset) {
		Optional<Account> admin = accounts.findByUsername(FIRST_ADMIN);
		if (accounts.count() > 0 && !reset) {
			return;
		}
		String hash = encode(FIRST_ADMIN, password);
		if (admin.isPresent()) {
			admin.get().changePassword(hash, false);
			admin.get().change(admin.get().getTeamId(), Role.OPERATOR, true);
			tokens.revokeIssuedBy(FIRST_ADMIN);
		}
		else {
			accounts.save(new Account(TeamService.DEFAULT_TEAM, FIRST_ADMIN, hash, Role.OPERATOR, false));
		}
	}

	@Override
	public LoginUser loadUserByUsername(String username) {
		return accounts.findByUsername(normalize(username))
			.filter(account -> !account.isSso())
			.map(LoginUser::new)
			.orElseThrow(() -> new UsernameNotFoundException("없는 계정입니다."));
	}

	/** 로그인한 뒤 비밀번호, 역할, 팀, 사용 여부가 바뀌었으면 비어 있다. */
	Optional<Account> current(LoginUser user) {
		return accounts.findByUsername(user.getUsername())
			.filter(account -> account.isActive() && account.getSessionVersion() == user.sessionVersion()
					&& account.getTeamId() == user.getTeamId());
	}

	public boolean exists(String username) {
		return accounts.findByUsername(normalize(username)).isPresent();
	}

	/** 작업 기록에 남길 팀. 없는 계정이면 비어 있다. */
	public Optional<Long> teamOf(String username) {
		return accounts.findByUsername(normalize(username)).map(Account::getTeamId);
	}

	@Transactional
	public void loggedIn(String username) {
		accounts.findByUsername(username).ifPresent(Account::loggedIn);
	}

	/** @param teamId 운영 권한만 고를 수 있다. null이면 볼 수 있는 모든 팀. @param pending 승인 대기만(true) 또는 빼고(false) */
	List<Account> search(LoginUser actor, Long teamId, String text, Boolean pending, String after) {
		String pattern = "%" + normalize(text).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
		return accounts.search(actor.isOperator() ? teamId : Long.valueOf(actor.getTeamId()), pattern, pending, after,
				Limit.of(PAGE));
	}

	/**
	 * 관리자가 정한 비밀번호는 임시다. 처음 로그인하면 본인이 바꿔야 한다.
	 * @param teamId null이면 만드는 사람의 팀
	 */
	Account create(LoginUser actor, String username, String password, Role role, Long teamId) {
		long team = teamId == null ? actor.getTeamId() : teamId;
		requireAllowed(actor, team, role);
		String name = normalize(username);
		if (!USERNAME.matcher(name).matches()) {
			throw ApiException.badRequest("아이디는 영문 소문자, 숫자, . _ @ + - 로 2~50자여야 합니다.");
		}
		if (exists(name)) {
			throw ApiException.conflict("이미 있는 아이디입니다: " + name);
		}
		try {
			return accounts.save(new Account(team, name, encode(name, password), role, true));
		}
		catch (DataIntegrityViolationException e) {
			throw ApiException.conflict("이미 있는 아이디입니다: " + name);
		}
	}

	@Transactional
	Account change(LoginUser actor, long id, Role role, boolean active, Long teamId) {
		List<Account> operators = accounts.findByRoleAndActiveTrue(Role.OPERATOR);
		Account account = manageable(actor, id);
		long team = teamId == null ? account.getTeamId() : teamId;
		requireAllowed(actor, team, role);
		boolean losesOperator = role != Role.OPERATOR || !active;
		if (losesOperator && operators.size() == 1 && operators.getFirst().getId() == id) {
			throw ApiException.conflict("마지막 운영 계정은 역할을 바꾸거나 중지할 수 없습니다. 다른 운영 계정을 먼저 만드세요.");
		}
		account.change(team, role, active);
		return account;
	}

	record PasswordReset(String username, int revokedTokens) {
	}

	/** 재설정은 남이 계정을 썼을지 모를 때 하므로, 그 계정이 발급한 API 토큰도 함께 폐기한다. */
	@Transactional
	PasswordReset resetPassword(LoginUser actor, long id, String password) {
		Account account = manageable(actor, id);
		requirePassword(account);
		account.changePassword(encode(account.getUsername(), password), true);
		return new PasswordReset(account.getUsername(), tokens.revokeIssuedBy(account.getUsername()));
	}

	/** @return 지금 비밀번호가 맞지 않으면 false */
	@Transactional
	boolean changeOwnPassword(String username, String current, String next) {
		Account account = accounts.findByUsername(username).orElseThrow();
		requirePassword(account);
		if (!encoder.matches(current, account.getPasswordHash())) {
			return false;
		}
		if (current.equals(next)) {
			throw ApiException.badRequest("지금과 다른 비밀번호를 쓰세요.");
		}
		account.changePassword(encode(username, next), false);
		return true;
	}

	private static void requirePassword(Account account) {
		if (account.isSso()) {
			throw ApiException.conflict("SSO 계정은 비밀번호가 없습니다. 회사 계정에서 바꾸세요.");
		}
	}

	/**
	 * SSO로 들어온 사람의 계정. 처음이면 기본 팀에 만든다. 이름이 같은 비밀번호 계정이 있어도 합치지 않는다. SSO의 이름과 이메일은
	 * 바뀔 수 있어, 합치면 남의 계정으로 들어갈 수 있기 때문이다.
	 * @param role 처음 온 사람의 권한. null이거나 팀이 둘 이상이면, 어느 팀 사람인지 확인하고 승인할 때까지
	 * 쓸 수 없다
	 */
	Account ssoAccount(String issuer, String subject, String preferredName, Role role) {
		return accounts.findBySsoIssuerAndSsoSubject(issuer, subject).orElseGet(() -> {
			Account created = Account.sso(TeamService.DEFAULT_TEAM, freeName(preferredName), issuer, subject,
					role == null ? Role.VIEWER : role, role != null && teams.hasOnlyDefault());
			try {
				return accounts.save(created);
			}
			catch (DataIntegrityViolationException e) {
				// 같은 사람이 동시에 두 번 들어왔으면 먼저 만들어진 계정을 쓴다
				return accounts.findBySsoIssuerAndSsoSubject(issuer, subject).orElseThrow(() -> e);
			}
		});
	}

	/** 쓸 수 없는 글자를 빼고, 이미 있으면 뒤에 번호를 붙인다. */
	private String freeName(String preferred) {
		String cleaned = normalize(preferred == null ? "" : preferred).replaceAll("[^a-z0-9._@+-]", "")
			.replaceAll("^[^a-z0-9]+", "");
		String base = cleaned.length() < 2 ? "sso-user" : cleaned.substring(0, Math.min(cleaned.length(), 44));
		String name = base;
		for (int number = 2; exists(name); number++) {
			name = base + "-" + number;
		}
		return name;
	}

	/** 팀 관리자는 자기 팀 계정만 볼 수 있고, 운영 계정은 바꿀 수 없다. 비밀번호를 재설정해 운영 권한을 얻는 일을 막는다. */
	private Account manageable(LoginUser actor, long id) {
		Account account = accounts.findById(id)
			.filter(found -> actor.isOperator() || found.getTeamId() == actor.getTeamId())
			.orElseThrow(() -> ApiException.notFound("계정을 찾을 수 없습니다: " + id));
		if (account.getRole() == Role.OPERATOR && !actor.isOperator()) {
			throw ApiException.forbidden("운영 계정은 운영 권한이 있는 사람만 바꿀 수 있습니다.");
		}
		return account;
	}

	private void requireAllowed(LoginUser actor, long teamId, Role role) {
		if (!actor.isOperator() && (teamId != actor.getTeamId() || role == Role.OPERATOR)) {
			throw ApiException.forbidden("다른 팀을 지정하거나 운영 권한을 주는 일은 운영 권한이 있는 사람만 할 수 있습니다.");
		}
		teams.name(teamId);
	}

	private String encode(String username, String password) {
		if (password == null || password.length() < MIN_PASSWORD_LENGTH
				|| password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
			throw ApiException.badRequest(
					"비밀번호는 " + MIN_PASSWORD_LENGTH + "자 이상, " + MAX_PASSWORD_BYTES + "바이트 이하여야 합니다.");
		}
		if (password.equalsIgnoreCase(username)) {
			throw ApiException.badRequest("아이디와 같은 비밀번호는 쓸 수 없습니다.");
		}
		return encoder.encode(password);
	}

	private static String normalize(String username) {
		return username.strip().toLowerCase(Locale.ROOT);
	}

}
