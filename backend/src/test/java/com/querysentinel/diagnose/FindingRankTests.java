package com.querysentinel.diagnose;

import static org.assertj.core.api.Assertions.assertThat;

import com.querysentinel.advisor.StaticIssue.Severity;
import java.util.List;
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

	private static Finding finding(String code, Severity severity, double totalMs) {
		var stats = totalMs == 0 ? null : new FoundQuery.Stats(1, totalMs, totalMs, 0, 0);
		return new Finding(severity, code, code, "t", null, "", "", null, null,
				List.of(new Finding.Place("s", 0, "SELECT 1", stats)), 1);
	}

}
