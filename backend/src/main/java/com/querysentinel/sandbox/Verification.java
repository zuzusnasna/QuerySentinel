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

	Verification(Long suggestionId) {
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
		boolean improved = timeImprovementPct >= MIN_IMPROVEMENT_PCT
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
