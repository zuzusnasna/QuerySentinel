package com.querysentinel.judge;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface CheckResultRepository extends JpaRepository<CheckResult, Long> {

	List<CheckResult> findTop30ByQueryIdOrderByIdDesc(Long queryId);

	/** 쿼리마다 가장 최근 점검 하나씩 */
	@Query("select c from CheckResult c where c.id in "
			+ "(select max(latest.id) from CheckResult latest where latest.queryId in :queryIds group by latest.queryId)")
	List<CheckResult> findLatest(Collection<Long> queryIds);

	Optional<CheckResult> findFirstByQueryIdOrderByIdDesc(Long queryId);

}
