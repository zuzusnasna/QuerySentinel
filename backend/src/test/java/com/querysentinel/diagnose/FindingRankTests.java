package com.querysentinel.diagnose;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.advisor.StaticIssue.Severity;
import com.querysentinel.advisor.StaticReview;
import com.querysentinel.common.Engine;
import com.querysentinel.measure.TableInfo;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class FindingRankTests {

	@Test
	void timeWeightedBySeverityAndNotesComeLast() {
		List<Finding> findings = Stream.of(finding("high-no-time", Severity.HIGH, 0), finding("high-small", Severity.HIGH, 10),
				finding("low-huge", Severity.LOW, 10_000), finding("low-no-time", Severity.LOW, 0), finding("medium-long", Severity.MEDIUM, 100))
			.sorted(FindingCollector.RANK)
			.toList();
		assertThat(findings).extracting(Finding::code).containsExactly("medium-long", "high-small", "high-no-time", "low-huge", "low-no-time");
	}

	@Test
	void unknownSizeStaysSevereOnlyForTablesThatKeepGrowing() {
		assertThat(severity(StaticReview.UNKNOWN_ROWS, Map.of("code", "varchar", "label", "varchar"))).isEqualTo(Severity.MEDIUM);
		assertThat(severity(StaticReview.UNKNOWN_ROWS, Map.of("code", "varchar", "created_at", "datetime"))).isEqualTo(Severity.HIGH);
		assertThat(severity(1_000_000, Map.of("code", "varchar"))).isEqualTo(Severity.HIGH);
	}

	private static Severity severity(long rows, Map<String, String> columns) {
		var table = new TableInfo("t", rows, columns, List.of());
		var collector = new FindingCollector(Map.of("t", table), Engine.MYSQL);
		collector.review(new FoundQuery("SELECT label FROM t WHERE code = ?", "s", 1, false, null));
		return collector.findings().getFirst().severity();
	}

	private static Finding finding(String code, Severity severity, double totalMs) {
		var stats = totalMs == 0 ? null : new FoundQuery.Stats(1, totalMs, totalMs, 0, 0);
		return new Finding(severity, code, code, "t", null, "", "", null, null,
				List.of(new Finding.Place("s", 0, "SELECT 1", stats)), 1);
	}

}
