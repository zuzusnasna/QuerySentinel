package com.querysentinel.advisor;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface SuggestionRepository extends JpaRepository<Suggestion, Long> {

	@Query("""
			select s from Suggestion s where s.id = :id
			and s.queryId in (select q.id from MonitoredQuery q where q.teamId = :teamId)
			""")
	Optional<Suggestion> findOfTeam(long id, long teamId);

	List<Suggestion> findByQueryIdAndSupersededFalseOrderById(Long queryId);

}
