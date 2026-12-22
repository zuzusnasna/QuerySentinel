package com.querysentinel.sandbox;

import com.querysentinel.common.JsonColumn;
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

	/** 시간이나 행 수가 이만큼은 줄어야 개선으로 본다. */
	private static final double MIN_IMPROVEMENT_PCT = 10;

	/** 시간이 이만큼 줄면 측정 범위가 겹쳐도 개선으로 본다. */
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

	void complete(Measurement before, Measurement after, Boolean resultEquivalent) {
		this.beforeId = before.getId();
		this.afterId = after.getId();
		this.timeImprovementPct = improvement(before.getExecTimeMs(), after.getExecTimeMs());
		this.rowsImprovementPct = before.isRowsPartial() || after.isRowsPartial() ? null
				: improvement(before.getRowsExamined(), after.getRowsExamined());
		this.resultEquivalent = resultEquivalent;
		if (Boolean.FALSE.equals(resultEquivalent)) {
			finish(Status.FAILED, "재작성한 쿼리의 결과가 원래 쿼리와 다릅니다. 적용하면 안 됩니다.");
			return;
		}
		boolean faster = timeImprovementPct >= CLEAR_IMPROVEMENT_PCT
				|| (timeImprovementPct >= MIN_IMPROVEMENT_PCT && isAlwaysFaster(before, after));
		boolean improved = faster
				|| (rowsImprovementPct != null && rowsImprovementPct >= MIN_IMPROVEMENT_PCT && timeImprovementPct > -MIN_IMPROVEMENT_PCT);
		finish(improved ? Status.VERIFIED : Status.NO_IMPROVEMENT, null);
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
