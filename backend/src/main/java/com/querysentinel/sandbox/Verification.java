package com.querysentinel.sandbox;

import com.querysentinel.common.JsonColumn;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.Measurement;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tools.jackson.core.type.TypeReference;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Verification {

	public enum Status {

		PENDING, RUNNING, VERIFIED, NO_IMPROVEMENT, FAILED, SKIPPED;

		static final Set<Status> IN_PROGRESS = EnumSet.of(PENDING, RUNNING);

	}

	/** 시간이 이만큼은 줄어야 개선으로 본다. */
	private static final double MIN_IMPROVEMENT_PCT = 10;

	/** 시간이 이만큼 줄면 측정 범위가 겹쳐도, 행이 이만큼 줄면 시간이 그대로여도 개선으로 본다. */
	private static final double CLEAR_IMPROVEMENT_PCT = 50;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long suggestionId;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	private Status status = Status.PENDING;

	private Long beforeId;

	private Long afterId;

	private Double timeImprovementPct;

	private Double rowsImprovementPct;

	/** 재작성일 때만 채운다. 원래 쿼리와 결과가 같은지 */
	private Boolean resultEquivalent;

	@Column(columnDefinition = "longtext")
	private String message;

	/** 인덱스를 더하는 수정안일 때만 채운다. 같은 테이블을 쓰는 다른 감시 쿼리의 변화 */
	@Convert(converter = ImpactsColumn.class)
	@Column(columnDefinition = "longtext")
	private List<QueryImpact> impacts;

	private Long indexSizeBytes;

	/** 인덱스를 더하기 전후에 1,000행을 넣는 시간. 잴 수 없는 테이블이면 null */
	private Double writeBeforeMs;

	private Double writeAfterMs;

	private LocalDateTime createdAt = LocalDateTime.now();

	private LocalDateTime finishedAt;

	/** 이 작업을 맡은 서버 */
	private String instanceId;

	Verification(Long suggestionId, String instanceId) {
		this.instanceId = instanceId;
		this.suggestionId = suggestionId;
	}

	void start() {
		this.status = Status.RUNNING;
	}

	/** @param mismatch 재작성한 쿼리를 쓰면 안 되는 이유. 없으면 null */
	void complete(Measurement before, Measurement after, Boolean resultEquivalent, String mismatch) {
		this.beforeId = before.getId();
		this.afterId = after.getId();
		this.timeImprovementPct = improvement(before.getExecTimeMs(), after.getExecTimeMs());
		this.rowsImprovementPct = before.isRowsPartial() || after.isRowsPartial() ? null
				: improvement(before.getRowsExamined(), after.getRowsExamined());
		this.resultEquivalent = resultEquivalent;
		if (mismatch != null) {
			finish(Status.FAILED, mismatch);
			return;
		}
		if (resultEquivalent == null && !usesNewIndex(before, after)) {
			finish(Status.NO_IMPROVEMENT, "옵티마이저가 새 인덱스를 쓰지 않았습니다. 시간 차이가 있어도 측정 오차입니다.");
			return;
		}
		// 실행 계획이 그대로면 읽는 방법이 같으므로, 작은 시간 차이는 측정 오차로 본다
		// 재작성이 행을 더 읽으면서 조금 빨라진 것은 데이터가 늘면 뒤집힌다. 행을 다 셀 수 없으면 늘지 않았다고 볼 수 없다
		boolean readsNoMore = rowsImprovementPct == null ? resultEquivalent == null : rowsImprovementPct > -MIN_IMPROVEMENT_PCT;
		boolean faster = timeImprovementPct >= CLEAR_IMPROVEMENT_PCT
				|| (timeImprovementPct >= MIN_IMPROVEMENT_PCT && readsNoMore && isAlwaysFaster(before, after) && !access(before).equals(access(after)));
		// 인덱스로 테이블의 대부분을 하나씩 찾으면 행은 줄어도 더 느릴 수 있다. 시간이 그대로면 행이 절반은 줄어야 한다
		boolean improved = faster || (rowsImprovementPct != null && rowsImprovementPct >= CLEAR_IMPROVEMENT_PCT
				&& timeImprovementPct > -MIN_IMPROVEMENT_PCT);
		finish(improved ? Status.VERIFIED : Status.NO_IMPROVEMENT, null);
	}

	private static List<String> access(Measurement measurement) {
		return measurement.getPlan().stream().map(row -> row.selectType() + " " + row.accessType() + " " + row.key()).toList();
	}

	private static boolean usesNewIndex(Measurement before, Measurement after) {
		// MIN, MAX만 구하면 인덱스 끝을 미리 읽고 테이블을 계획에서 뺀다
		if (after.getPlan().stream().anyMatch(row -> row.extraContains("optimized away"))) {
			return true;
		}
		Set<String> existing = before.getIndexes().stream().map(IndexInfo::name).collect(Collectors.toSet());
		return after.getPlan()
			.stream()
			.filter(row -> row.key() != null)
			.flatMap(row -> Stream.of(row.key().split(",")))
			.anyMatch(key -> !existing.contains(key) && !key.startsWith("<"));
	}

	void recordIndexCost(List<QueryImpact> impacts, long indexSizeBytes, Double writeBeforeMs,
			Double writeAfterMs) {
		this.writeBeforeMs = writeBeforeMs;
		this.writeAfterMs = writeAfterMs;
		this.impacts = impacts;
		this.indexSizeBytes = indexSizeBytes;
	}

	void finish(Status status, String message) {
		this.status = status;
		this.message = message;
		this.finishedAt = LocalDateTime.now();
	}

	/** 가장 느렸던 적용 후가 가장 빨랐던 적용 전보다 빠르면, 측정 오차로 볼 수 없다. */
	private static boolean isAlwaysFaster(Measurement before, Measurement after) {
		return before.getMinTimeMs() != null && after.getMaxTimeMs() != null
				&& after.getMaxTimeMs() < before.getMinTimeMs();
	}

	private static double improvement(double before, double after) {
		return before <= 0 ? 0 : (before - after) / before * 100;
	}

	static class ImpactsColumn extends JsonColumn<List<QueryImpact>> {

		ImpactsColumn() {
			super(new TypeReference<>() {
			});
		}

	}

}
