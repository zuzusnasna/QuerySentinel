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
			return measurements.save(measureOnce(query, Kind.BASELINE));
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
			Measurement current = measureOnce(query, Kind.CURRENT);
			if (isSlowOnlyByTime(baseline, current)) {
				// 순간적인 부하를 회귀로 알리지 않도록 한 번 더 재고 빠른 쪽을 쓴다
				Measurement again = measureOnce(query, Kind.CURRENT);
				current = again.getExecTimeMs() < current.getExecTimeMs() ? again : current;
			}
			current = measurements.save(current);
			return checks.save(new CheckResult(query.getId(), baseline.getId(), current.getId(),
					judge.judge(baseline, current)));
		}
		catch (MeasurementFailedException e) {
			Verdict failed = new Verdict(Status.FAIL, List.of("쿼리를 실행하지 못했습니다: " + e.getMessage()), null, null,
					false);
			return checks.save(new CheckResult(query.getId(), baseline.getId(), null, failed));
		}
	}

	/** 실행 계획과 조회 행 수는 그대로인데 시간만 느려졌는지 */
	private boolean isSlowOnlyByTime(Measurement baseline, Measurement current) {
		Verdict verdict = judge.judge(baseline, current);
		return verdict.status() != Status.OK && !verdict.planChanged()
				&& current.getRowsExamined() <= baseline.getRowsExamined();
	}

	private Measurement measureOnce(MonitoredQuery query, Kind kind) {
		return new Measurement(query.getId(), kind,
				measurer.measure(targetDatabase, targetSchema, query.getExecutableSql()));
	}

}
