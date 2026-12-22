package com.querysentinel.judge;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CheckResultRepository extends JpaRepository<CheckResult, Long> {

	Optional<CheckResult> findFirstByQueryIdOrderByIdDesc(Long queryId);

}
