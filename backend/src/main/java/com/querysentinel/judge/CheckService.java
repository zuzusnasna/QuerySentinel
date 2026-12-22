package com.querysentinel.judge;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.QsProperties;
import com.querysentinel.common.SqlDatabase;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.MeasurementFailedException;
import com.querysentinel.measure.MeasurementRepository;
import com.querysentinel.measure.QueryMeasurer;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class CheckService {

	private final QueryService queries;

	private final QueryMeasurer measurer;

	private final RegressionJudge judge;

	private final MeasurementRepository measurements;

	private final CheckResultRepository checks;

	private final SqlDatabase targetDatabase;

	private final String targetSchema;

	CheckService(QueryService queries, QueryMeasurer measurer, RegressionJudge judge,
			MeasurementRepository measurements, CheckResultRepository checks, SqlDatabase targetDatabase,
			QsProperties properties) {
		this.queries = queries;
		this.measurer = measurer;
		this.judge = judge;
		this.measurements = measurements;
		this.checks = checks;
		this.targetDatabase = targetDatabase;
		this.targetSchema = properties.target().schema();
	}

	public Measurement measureBaseline(long queryId) {
		MonitoredQuery query = queries.get(queryId);
		try {
			return measureTarget(query, Kind.BASELINE);
		}
		catch (MeasurementFailedException e) {
			throw ApiException.conflict("기준을 측정하지 못했습니다: " + e.getMessage());
		}
	}

	public CheckResult check(long queryId) {
		MonitoredQuery query = queries.get(queryId);
		Measurement baseline = measurements.findFirstByQueryIdAndKindOrderByIdDesc(queryId, Kind.BASELINE)
			.orElseThrow(() -> ApiException.conflict("기준 측정이 없습니다. 먼저 기준을 측정하세요."));
		return check(query, baseline);
	}

	/** 기준이 있는 쿼리만 점검한다. 하나가 실행에 실패해도 나머지는 계속 점검한다. */
	public List<CheckResult> checkAll() {
		List<CheckResult> results = new ArrayList<>();
		for (MonitoredQuery query : queries.findAll()) {
			measurements.findFirstByQueryIdAndKindOrderByIdDesc(query.getId(), Kind.BASELINE)
				.ifPresent(baseline -> results.add(check(query, baseline)));
		}
		return results;
	}

	private CheckResult check(MonitoredQuery query, Measurement baseline) {
		try {
			Measurement current = measureTarget(query, Kind.CURRENT);
			return checks.save(new CheckResult(query.getId(), baseline.getId(), current.getId(),
					judge.judge(baseline, current)));
		}
		catch (MeasurementFailedException e) {
			Verdict failed = new Verdict(Status.FAIL, List.of("쿼리를 실행하지 못했습니다: " + e.getMessage()), null, null,
					false);
			return checks.save(new CheckResult(query.getId(), baseline.getId(), null, failed));
		}
	}

	private Measurement measureTarget(MonitoredQuery query, Kind kind) {
		return measurements.save(new Measurement(query.getId(), kind,
				measurer.measure(targetDatabase, targetSchema, query.getExecutableSql())));
	}

}
