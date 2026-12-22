package com.querysentinel.experiment;

import com.querysentinel.experiment.Experiment.Kind;
import com.querysentinel.experiment.Experiment.Status;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

interface ExperimentRepository extends JpaRepository<Experiment, Long> {

	Optional<Experiment> findByIdAndTeamId(long id, long teamId);

	boolean existsByTeamIdAndStatusIn(long teamId, Collection<Status> statuses);

	List<Experiment> findByStatusIn(Collection<Status> statuses);

	List<Experiment> findTop10ByTeamIdAndKindOrderByIdDesc(long teamId, Kind kind);

}
