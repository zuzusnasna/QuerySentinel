package com.querysentinel.measure;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MeasurementRepository extends JpaRepository<Measurement, Long> {

	Optional<Measurement> findFirstByQueryIdAndKindOrderByIdDesc(Long queryId, Measurement.Kind kind);

}
