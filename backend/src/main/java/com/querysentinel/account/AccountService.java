package com.querysentinel.account;

import com.querysentinel.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.dao.DataIntegrityViolationException;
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

	private static final int MIN_PASSWORD_LENGTH = 12;

	/** BCrypt가 받는 최대 길이 */
	private static final int MAX_PASSWORD_BYTES = 72;

	private final AccountRepository accounts;

	private final PasswordEncoder encoder;

	AccountService(AccountRepository accounts, PasswordEncoder encoder) {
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
			admin.get().change(Role.ADMIN, true);
		}
		else {
			accounts.save(new Account(FIRST_ADMIN, hash, Role.ADMIN, false));
		}
	}

	@Override
	public LoginUser loadUserByUsername(String username) {
		return accounts.findByUsername(normalize(username))
			.filter(account -> !account.isSso())
			.map(LoginUser::new)
			.orElseThrow(() -> new UsernameNotFoundException("없는 계정입니다."));
	}

	/** 로그인한 뒤 비밀번호, 역할, 사용 여부가 바뀌었으면 비어 있다. */
	Optional<Account> current(LoginUser user) {
		return accounts.findByUsername(user.getUsername())
			.filter(account -> account.isActive() && account.getSessionVersion() == user.sessionVersion());
	}

	public boolean exists(String username) {
		return accounts.findByUsername(normalize(username)).isPresent();
	}

	@Transactional
	public void loggedIn(String username) {
		accounts.findByUsername(username).ifPresent(Account::loggedIn);
	}

	List<Account> findAll() {
		return accounts.findAllByOrderByUsername();
	}

	/** 관리자가 정한 비밀번호는 임시다. 처음 로그인하면 본인이 바꿔야 한다. */
	Account create(String username, String password, Role role) {
		String name = normalize(username);
		if (!USERNAME.matcher(name).matches()) {
			throw ApiException.badRequest("아이디는 영문 소문자, 숫자, . _ @ + - 로 2~50자여야 합니다.");
		}
		if (exists(name)) {
			throw ApiException.conflict("이미 있는 아이디입니다: " + name);
		}
		try {
			return accounts.save(new Account(name, encode(name, password), role, true));
		}
		catch (DataIntegrityViolationException e) {
			throw ApiException.conflict("이미 있는 아이디입니다: " + name);
		}
	}

	@Transactional
	Account change(long id, Role role, boolean active) {
		List<Account> admins = accounts.findByRoleAndActiveTrue(Role.ADMIN);
		Account account = get(id);
		boolean losesAdmin = role != Role.ADMIN || !active;
		if (losesAdmin && admins.size() == 1 && admins.getFirst().getId() == id) {
			throw ApiException.conflict("마지막 관리자는 역할을 바꾸거나 중지할 수 없습니다. 다른 관리자를 먼저 만드세요.");
		}
		account.change(role, active);
		return account;
	}

	@Transactional
	Account resetPassword(long id, String password) {
		Account account = get(id);
		requirePassword(account);
		account.changePassword(encode(account.getUsername(), password), true);
		return account;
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
	 * SSO로 들어온 사람의 계정. 처음이면 만든다. 이름이 같은 비밀번호 계정이 있어도 합치지 않는다. SSO의 이름과 이메일은
	 * 바뀔 수 있어, 합치면 남의 계정으로 들어갈 수 있기 때문이다.
	 * @param role 처음 온 사람의 권한. null이면 관리자가 승인할 때까지 쓸 수 없다
	 */
	Account ssoAccount(String issuer, String subject, String preferredName, Role role) {
		return accounts.findBySsoIssuerAndSsoSubject(issuer, subject).orElseGet(() -> {
			Account created = Account.sso(freeName(preferredName), issuer, subject, role == null ? Role.VIEWER : role,
					role != null);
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

	private Account get(long id) {
		return accounts.findById(id).orElseThrow(() -> ApiException.notFound("계정을 찾을 수 없습니다: " + id));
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
