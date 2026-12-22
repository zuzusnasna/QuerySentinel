package com.querysentinel.judge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.ClusterLock;
import com.querysentinel.common.QsProperties;
import com.querysentinel.measure.MeasuredValues;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.MeasurementRepository;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.QueryMeasurer;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import com.querysentinel.query.QueryVariant;
import com.querysentinel.team.TeamDatabase;
import com.querysentinel.team.TeamDatabases;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CheckServiceTests {

	private final QueryService queries = mock();

	private final QueryMeasurer measurer = mock();

	private final MeasurementRepository measurements = mock();

	private final CheckResultRepository checks = mock();

	private final QsProperties properties = new QsProperties(null, null, null,
			null, new QsProperties.Judge(1.5, 3.0, 5, 100), null, null, null);

	private final ClusterLock locks = mock();

	private final TeamDatabases databases = mock();

	private final CheckService service = new CheckService(queries, measurer, new RegressionJudge(properties),
			measurements, checks, databases, locks);

	@BeforeEach
	void baselineIs30ms() {
		when(locks.tryAcquire(any(), any())).thenReturn(() -> {
		});
		when(databases.of(1)).thenReturn(new TeamDatabase(null, "sample", null));
		when(queries.get(anyLong(), anyLong())).thenReturn(new MonitoredQuery(1, "q", "SELECT ?", List.of(new QueryVariant(List.of(1), "SELECT 1"), new QueryVariant(List.of(2), "SELECT 2"))));
		baselines(new Measurement(1L, Kind.BASELINE, values(30, 1000)));
		when(measurements.save(any())).thenAnswer(call -> call.getArgument(0));
		when(checks.save(any())).thenAnswer(call -> call.getArgument(0));
	}

	@Test
	void doesNotMeasureWhileAnotherServerIsChecking() {
		when(locks.tryAcquire(any(), any())).thenReturn(null);
		assertThatThrownBy(() -> service.check(1, 1)).isInstanceOf(ApiException.class);
		assertThatThrownBy(() -> service.checkAll(1, Duration.ZERO)).isInstanceOf(ApiException.class);
		verify(measurer, times(0)).measure(any(), any(), any());
	}

	@Test
	void slowOnceWithSamePlanIsMeasuredAgain() {
		when(measurer.measure(any(), any(), any())).thenReturn(values(50, 1000), values(31, 1000));
		assertThat(service.check(1, 1).getStatus()).isEqualTo(Status.OK);
		verify(measurements, times(1)).save(any());
	}

	@Test
	void slowTwiceIsReportedWithFasterTime() {
		when(measurer.measure(any(), any(), any())).thenReturn(values(60, 1000), values(200, 1000));
		CheckResult result = service.check(1, 1);
		assertThat(result.getStatus()).isEqualTo(Status.WARN);
		assertThat(result.getTimeRatio()).isEqualTo(2);
	}

	@Test
	void moreRowsIsReportedWithoutMeasuringAgain() {
		when(measurer.measure(any(), any(), any())).thenReturn(values(50, 5000));
		assertThat(service.check(1, 1).getStatus()).isEqualTo(Status.FAIL);
		verify(measurer, times(1)).measure(any(), any(), any());
	}

	@Test
	void worstParameterSetDecidesTheResult() {
		baselines(new Measurement(1L, 0, Kind.BASELINE, values(30, 1000)),
				new Measurement(1L, 1, Kind.BASELINE, values(10, 1000)));
		when(measurer.measure(any(), any(), eq("SELECT 1"))).thenReturn(values(30, 1000));
		when(measurer.measure(any(), any(), eq("SELECT 2"))).thenReturn(values(90, 9000));
		CheckResult result = service.check(1, 1);
		assertThat(result.getStatus()).isEqualTo(Status.FAIL);
		assertThat(result.getVariant()).isEqualTo(1);
		assertThat(result.getVariants()).extracting(VariantResult::status).containsExactly(Status.OK, Status.FAIL);
		assertThat(result.getVariants()).extracting(VariantResult::params).containsExactly(List.of(1), List.of(2));
	}

	@Test
	void timeWithinUsualNoiseIsOkButExplained() {
		when(checks.findTop30ByQueryIdOrderByIdDesc(any()))
			.thenReturn(Stream.of(30.0, 31.0, 29.0, 50.0, 30.0).map(this::pastCheck).toList());
		when(measurer.measure(any(), any(), any())).thenReturn(values(50, 1000));
		CheckResult result = service.check(1, 1);
		assertThat(result.getStatus()).isEqualTo(Status.OK);
		assertThat(result.getReasons()).singleElement().asString().contains("평소 오차");
	}

	private CheckResult pastCheck(double ms) {
		return new CheckResult(1L, 1L, 1L, 0, new Verdict(Status.OK, List.of(), 1.0, 1.0, false),
				List.of(new VariantResult(0, List.of(), Status.OK, false, 30, ms, 1000L, 1000L)));
	}

	private void baselines(Measurement... measured) {
		when(measurements.findLatest(eq(Kind.BASELINE), any())).thenReturn(List.of(measured));
	}

	private static MeasuredValues values(double ms, long rows) {
		return new MeasuredValues(ms, rows, 1, List.of(new PlanRow("SIMPLE", "t", "ALL", null, null, rows, 100.0, null)),
				null, List.of(), 5);
	}

}
