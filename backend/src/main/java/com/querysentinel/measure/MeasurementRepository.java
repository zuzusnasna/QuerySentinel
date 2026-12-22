package com.querysentinel.measure;

import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface MeasurementRepository extends JpaRepository<Measurement, Long> {

	/** 쿼리와 파라미터 세트마다 가장 최근 측정 하나씩 */
	@Query("""
			select m from Measurement m join (
				select max(each.id) as id from Measurement each
				where each.kind = :kind and each.queryId in :queryIds
				group by each.queryId, each.variant) latest on latest.id = m.id
			order by m.queryId, m.variant
			""")
	List<Measurement> findLatest(Measurement.Kind kind, Collection<Long> queryIds);

}
