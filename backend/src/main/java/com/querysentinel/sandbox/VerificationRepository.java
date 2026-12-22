package com.querysentinel.sandbox;

import com.querysentinel.sandbox.Verification.Status;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface VerificationRepository extends JpaRepository<Verification, Long> {

	Optional<Verification> findFirstBySuggestionIdOrderByIdDesc(Long suggestionId);

	@Query("""
			select count(v) from Verification v where v.status in :statuses and v.suggestionId in (
				select s.id from Suggestion s, MonitoredQuery q where q.id = s.queryId and q.teamId = :teamId)
			""")
	long countOfTeam(long teamId, Collection<Status> statuses);

	@Query("""
			select v from Verification v where v.status in :statuses and v.suggestionId in (
				select s.id from Suggestion s, MonitoredQuery q where q.id = s.queryId and q.teamId = :teamId)
			order by v.id
			""")
	List<Verification> findOfTeam(long teamId, Collection<Status> statuses);

	List<Verification> findByStatusInOrderById(Collection<Status> statuses);

}
