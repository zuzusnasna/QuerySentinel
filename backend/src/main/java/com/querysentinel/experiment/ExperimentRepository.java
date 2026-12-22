package com.querysentinel.experiment;

import com.querysentinel.experiment.Experiment.Kind;
import com.querysentinel.experiment.Experiment.Status;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

interface ExperimentRepository extends JpaRepository<Experiment, Long> {

	List<Experiment> findByStatusIn(Collection<Status> statuses);

	List<Experiment> findTop10ByKindOrderByIdDesc(Kind kind);

}
