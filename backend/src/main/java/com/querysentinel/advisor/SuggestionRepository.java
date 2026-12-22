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

	@Query(value = """
			SELECT s.* FROM suggestion s LEFT JOIN applied_fix f ON f.suggestion_id = s.id
			WHERE s.query_id = :queryId AND (s.superseded = 0 OR f.suggestion_id IS NOT NULL) ORDER BY s.id
			""", nativeQuery = true)
	List<Suggestion> findShown(long queryId);

	List<Suggestion> findByQueryIdAndSupersededFalseOrderById(Long queryId);

}
