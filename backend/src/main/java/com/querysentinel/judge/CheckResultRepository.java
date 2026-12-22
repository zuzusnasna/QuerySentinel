package com.querysentinel.judge;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface CheckResultRepository extends JpaRepository<CheckResult, Long> {

	List<CheckResult> findTop30ByQueryIdOrderByIdDesc(Long queryId);

	/** 쿼리마다 가장 최근 점검 하나씩. IN 하위 쿼리로 쓰면 MySQL이 이력 전체를 훑어 조인으로 쓴다. */
	@Query("""
			select c from CheckResult c join (
				select max(each.id) as id from CheckResult each
				where each.queryId in :queryIds group by each.queryId) latest on latest.id = c.id
			""")
	List<CheckResult> findLatest(Collection<Long> queryIds);

	Optional<CheckResult> findFirstByQueryIdOrderByIdDesc(Long queryId);

}
