package com.querysentinel.judge;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CheckResultRepository extends JpaRepository<CheckResult, Long> {

	List<CheckResult> findTop30ByQueryIdOrderByIdDesc(Long queryId);

	Optional<CheckResult> findFirstByQueryIdOrderByIdDesc(Long queryId);

}
