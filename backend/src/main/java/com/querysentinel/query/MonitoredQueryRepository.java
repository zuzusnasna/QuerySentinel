package com.querysentinel.query;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

interface MonitoredQueryRepository extends JpaRepository<MonitoredQuery, Long> {

	List<MonitoredQuery> findByTeamIdAndActiveTrueOrderById(long teamId);

	Optional<MonitoredQuery> findByIdAndTeamIdAndActiveTrue(long id, long teamId);

	Optional<MonitoredQuery> findByIdAndTeamId(long id, long teamId);

	boolean existsByTeamIdAndNameAndActiveTrue(long teamId, String name);

}
