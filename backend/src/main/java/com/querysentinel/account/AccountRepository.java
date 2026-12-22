package com.querysentinel.account;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

interface AccountRepository extends JpaRepository<Account, Long> {

	Optional<Account> findByUsername(String username);

	Optional<Account> findBySsoIssuerAndSsoSubject(String issuer, String subject);

	List<Account> findAllByOrderByUsername();

	/** 관리자 둘이 동시에 서로를 내려 관리자가 없어지는 일을 막으려고 잠근다. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	List<Account> findByRoleAndActiveTrue(Role role);

}
