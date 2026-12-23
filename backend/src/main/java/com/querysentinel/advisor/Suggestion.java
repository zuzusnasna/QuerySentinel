package com.querysentinel.advisor;

import com.querysentinel.measure.Measurement;
import com.querysentinel.measure.PlanRow;
import com.querysentinel.common.JsonColumn;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tools.jackson.core.type.TypeReference;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Suggestion {

	public enum Type {

		INDEX, REWRITE, CACHE

	}

	public enum GuardStatus {

		PASSED, REJECTED

	}

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long queryId;

	/** 수정안을 만들 때 본 파라미터 세트 */
	private int variant;

	private String ruleCode;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	private Type type;

	@Column(columnDefinition = "longtext")
	private String ddl;

	@Column(columnDefinition = "longtext")
	private String rewrittenSql;

	@Column(columnDefinition = "longtext")
	private String cacheGuide;

	@Column(columnDefinition = "longtext")
	private String rationale;

	@Column(columnDefinition = "longtext")
	private String expectedImprovement;

	/** 적용한 뒤 읽을 것으로 예상한 행 수. 예상할 수 없으면 null */
	private Long predictedRows;

	/** 수정안을 만들 때 본 측정값. 행을 일부만 셌으면 sourceRows는 null */
	private Double sourceMs;

	private Long sourceRows;

	/** 수정안을 만들 때 본 EXPLAIN */
	@Convert(converter = EvidenceColumn.class)
	@Column(columnDefinition = "longtext")
	private List<PlanRow> evidence;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	private GuardStatus guardStatus;

	@Column(columnDefinition = "longtext")
	private String guardReason;

	/** 더 새로운 분석에서 나오지 않은 지난 수정안 */
	private boolean superseded;

	private LocalDateTime createdAt = LocalDateTime.now();

	Suggestion(Long queryId, int variant, Draft draft, Measurement source, String guardReason) {
		this.queryId = queryId;
		this.variant = variant;
		this.ruleCode = draft.ruleCode();
		this.type = draft.type();
		this.ddl = draft.ddl();
		this.rewrittenSql = draft.rewrittenSql();
		this.cacheGuide = draft.cacheGuide();
		this.rationale = draft.rationale();
		this.expectedImprovement = draft.expectedImprovement();
		this.predictedRows = draft.predictedRows();
		basedOn(source);
		this.guardStatus = guardReason == null ? GuardStatus.PASSED : GuardStatus.REJECTED;
		this.guardReason = guardReason;
	}

	/** 다시 분석했을 때 고칠 방법이 그대로면, 지금 데이터로 계산한 설명과 예상으로 바꾼다. */
	void refresh(Draft draft, Measurement source) {
		this.rationale = draft.rationale();
		this.expectedImprovement = draft.expectedImprovement();
		this.predictedRows = draft.predictedRows();
		basedOn(source);
	}

	private void basedOn(Measurement source) {
		this.evidence = source.getPlan();
		this.sourceMs = source.getExecTimeMs();
		this.sourceRows = source.isRowsPartial() ? null : source.getRowsExamined();
	}

	boolean isSameFix(Draft draft) {
		return Objects.equals(ddl, draft.ddl()) && Objects.equals(rewrittenSql, draft.rewrittenSql())
				&& Objects.equals(cacheGuide, draft.cacheGuide());
	}

	public boolean isFromLlm() {
		return LlmAdvisor.RULE_CODE.equals(ruleCode);
	}

	void supersede() {
		this.superseded = true;
	}

	static class EvidenceColumn extends JsonColumn<List<PlanRow>> {

		EvidenceColumn() {
			super(new TypeReference<>() {
			});
		}

	}

}
