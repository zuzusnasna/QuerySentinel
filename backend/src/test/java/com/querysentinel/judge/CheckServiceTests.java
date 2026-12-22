package com.querysentinel.judge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.querysentinel.common.QsProperties;
import com.querysentinel.measure.MeasuredValues;
import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.Measurement.Kind;
import com.querysentinel.measure.MeasurementRepository;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.measure.QueryMeasurer;
import com.querysentinel.query.MonitoredQuery;
import com.querysentinel.query.QueryService;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CheckServiceTests {

	private final QueryService queries = mock();

	private final QueryMeasurer measurer = mock();

	private final MeasurementRepository measurements = mock();

	private final CheckResultRepository checks = mock();

	private final QsProperties properties = new QsProperties(new QsProperties.Target(null, null, null, "sample"), null,
			null, new QsProperties.Judge(1.5, 3.0, 5, 100));

	private final CheckService service = new CheckService(queries, measurer, new RegressionJudge(properties),
			measurements, checks, null, properties);

	@BeforeEach
	void baselineIs30ms() {
		when(queries.get(anyLong())).thenReturn(new MonitoredQuery("q", "SELECT 1", List.of(), "SELECT 1"));
		when(measurements.findFirstByQueryIdAndKindOrderByIdDesc(1L, Kind.BASELINE))
			.thenReturn(Optional.of(new Measurement(1L, Kind.BASELINE, values(30, 1000))));
		when(measurements.save(any())).thenAnswer(call -> call.getArgument(0));
		when(checks.save(any())).thenAnswer(call -> call.getArgument(0));
	}

	@Test
	void slowOnceWithSamePlanIsMeasuredAgain() {
		when(measurer.measure(any(), any(), any())).thenReturn(values(50, 1000), values(31, 1000));
		assertThat(service.check(1).getStatus()).isEqualTo(Status.OK);
		verify(measurements, times(1)).save(any());
	}

	@Test
	void slowTwiceIsReportedWithFasterTime() {
		when(measurer.measure(any(), any(), any())).thenReturn(values(60, 1000), values(200, 1000));
		CheckResult result = service.check(1);
		assertThat(result.getStatus()).isEqualTo(Status.WARN);
		assertThat(result.getTimeRatio()).isEqualTo(2);
	}

	@Test
	void moreRowsIsReportedWithoutMeasuringAgain() {
		when(measurer.measure(any(), any(), any())).thenReturn(values(50, 5000));
		assertThat(service.check(1).getStatus()).isEqualTo(Status.FAIL);
		verify(measurer, times(1)).measure(any(), any(), any());
	}

	private static MeasuredValues values(double ms, long rows) {
		return new MeasuredValues(ms, rows, 1, List.of(new PlanRow("SIMPLE", "t", "ALL", null, null, rows, 100.0, null)),
				null, List.of(), 5);
	}

}
