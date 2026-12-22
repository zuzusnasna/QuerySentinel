package com.querysentinel.account;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface AccountRepository extends JpaRepository<Account, Long> {

	Optional<Account> findByUsername(String username);

	Optional<Account> findBySsoIssuerAndSsoSubject(String issuer, String subject);

	/** 아이디 순으로 한 쪽. @param teamId null이면 모든 팀. @param pending null이면 가리지 않는다. @param pattern LIKE 식이고 !로 이스케이프한다 */
	@Query("""
			select a from Account a
			where (:teamId is null or a.teamId = :teamId) and a.username > :after and a.username like :pattern escape '!'
			and (:pending is null or :pending = (case when a.ssoSubject is not null and a.active = false
				and a.lastLoginAt is null and a.sessionVersion = 0 then true else false end))
			order by a.username
			""")
	List<Account> search(Long teamId, String pattern, Boolean pending, String after, Limit limit);

	/** 관리자 둘이 동시에 서로를 내려 관리자가 없어지는 일을 막으려고 잠근다. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	List<Account> findByRoleAndActiveTrue(Role role);

}
