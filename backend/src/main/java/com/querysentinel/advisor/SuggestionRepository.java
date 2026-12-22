package com.querysentinel.advisor;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SuggestionRepository extends JpaRepository<Suggestion, Long> {

	List<Suggestion> findByQueryIdAndSupersededFalseOrderById(Long queryId);

}
