package com.querysentinel.sandbox;

import com.querysentinel.sandbox.Verification.Status;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface VerificationRepository extends JpaRepository<Verification, Long> {

	Optional<Verification> findFirstBySuggestionIdOrderByIdDesc(Long suggestionId);

	long countByStatusIn(Collection<Status> statuses);

	List<Verification> findByStatusInOrderById(Collection<Status> statuses);

}
