package com.querysentinel.sandbox;

import com.querysentinel.judge.Status;
import com.querysentinel.judge.Verdict;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.MeasurementFailedException;
import com.querysentinel.measure.PlanExplainer;
import com.querysentinel.measure.QueryMeasurer;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.SelectParser;
import com.querysentinel.team.TeamDatabase;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 샌드박스를 바꾸기 전후에 감시 쿼리들을 모든 파라미터 세트로 재서 비교한다. 측정 이력에는 남기지 않는다. */
@Component
public class ImpactProbe {

	/** 바꾸기 전에 잰 값 하나 */
	public record Before(MonitoredQuery query, Measurement measured) {
	}

	private static final Logger log = LoggerFactory.getLogger(ImpactProbe.class);

	/** 판정이 나쁜 순, 같으면 바꾼 뒤 느린 순 */
	private static final Comparator<QueryImpact> SEVERITY = Comparator.comparing(QueryImpact::status)
		.thenComparing(QueryImpact::afterMs, Comparator.nullsLast(Comparator.naturalOrder()));

	private final QueryMeasurer measurer;

	ImpactProbe(QueryMeasurer measurer) {
		this.measurer = measurer;
	}

	public static Set<String> tables(MonitoredQuery query) {
		return SelectParser.parse(query.getExecutableSql()).tables();
	}

	/** 바꾸기 전부터 실행되지 않는 쿼리는 비교할 수 없어 뺀다. */
	public List<Before> measure(TeamDatabase database, Collection<MonitoredQuery> queries, String schema) {
		List<Before> measured = new ArrayList<>();
		for (MonitoredQuery query : queries) {
			for (int variant = 0; variant < query.variants().size(); variant++) {
				try {
					measured.add(new Before(query, measureOnce(database, query, variant, schema)));
				}
				catch (MeasurementFailedException e) {
					log.warn("쿼리 {}의 영향을 재지 못했습니다: {}", query.getId(), e.getMessage());
				}
			}
		}
		return measured;
	}

	/** 쿼리마다 가장 나빠진 파라미터 세트 하나로 요약하고, 나쁜 것부터 돌려준다. */
	public List<QueryImpact> compare(TeamDatabase database, List<Before> before, String schema,
			BiFunction<Measurement, Measurement, Verdict> judge) {
		List<QueryImpact> worst = new ArrayList<>();
		for (Before each : before) {
			QueryImpact impact = compare(database, each, schema, judge);
			QueryImpact known = worst.stream().filter(other -> other.queryId() == impact.queryId()).findFirst().orElse(null);
			if (known == null) {
				worst.add(impact);
			}
			else if (SEVERITY.compare(impact, known) > 0) {
				worst.set(worst.indexOf(known), impact);
			}
		}
		return worst.stream().sorted(SEVERITY.reversed()).toList();
	}

	private QueryImpact compare(TeamDatabase database, Before before, String schema,
			BiFunction<Measurement, Measurement, Verdict> judge) {
		MonitoredQuery query = before.query();
		Measurement was = before.measured();
		try {
			Measurement now = measureOnce(database, query, was.getVariant(), schema);
			Verdict verdict = judge.apply(was, now);
			List<String> details = new ArrayList<>(verdict.reasons());
			details.addAll(PlanExplainer.explain(was.getPlan(), now.getPlan()));
			boolean comparable = now.rowsRatioTo(was) != null;
			return new QueryImpact(query.getId(), query.getName(), verdict.status(), was.getExecTimeMs(),
					now.getExecTimeMs(), comparable ? was.getRowsExamined() : null,
					comparable ? now.getRowsExamined() : null, details);
		}
		catch (MeasurementFailedException e) {
			return new QueryImpact(query.getId(), query.getName(), Status.FAIL, was.getExecTimeMs(), null,
					was.getRowsExamined(), null, Verdict.notExecutable(e.getMessage()).reasons());
		}
	}

	private Measurement measureOnce(TeamDatabase database, MonitoredQuery query, int variant, String schema) {
		return new Measurement(query.getId(), variant, Kind.SANDBOX_BEFORE,
				measurer.measure(database.sandbox(), schema, query.sql(variant)));
	}

	/** 데이터는 그대로이므로, 실행 계획이 같고 조회 행 수가 늘지 않았으면 시간 차이는 스키마 변경이 아니라 측정 오차로 본다. */
	public static Verdict ignoringNoise(Verdict verdict) {
		return verdict.isSlowOnlyByTime()
				? new Verdict(Status.OK, List.of(), verdict.timeRatio(), verdict.rowsRatio(), false) : verdict;
	}

}
