package com.querysentinel.judge;

import com.querysentinel.common.JsonColumn;
import com.querysentinel.common.StringListColumn;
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
import java.util.Optional;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tools.jackson.core.type.TypeReference;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CheckResult {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long queryId;

	/** 판정을 정한(가장 나쁜) 파라미터 세트 */
	private int variant;

	private Long baselineId;

	/** 현재 쿼리를 실행하지 못했으면 null */
	private Long currentId;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	private Status status;

	@Convert(converter = StringListColumn.class)
	@Column(columnDefinition = "longtext")
	private List<String> reasons;

	private Double timeRatio;

	private Double rowsRatio;

	private boolean planChanged;

	/** 파라미터 세트별 결과. 이 기능이 생기기 전의 점검은 null */
	@Convert(converter = VariantsColumn.class)
	@Column(columnDefinition = "longtext")
	private List<VariantResult> variants;

	private LocalDateTime checkedAt = LocalDateTime.now();

	CheckResult(Long queryId, Long baselineId, Long currentId, int variant, Verdict verdict,
			List<VariantResult> variants) {
		this.variant = variant;
		this.variants = variants;
		this.queryId = queryId;
		this.baselineId = baselineId;
		this.currentId = currentId;
		this.status = verdict.status();
		this.reasons = verdict.reasons();
		this.timeRatio = verdict.timeRatio();
		this.rowsRatio = verdict.rowsRatio();
		this.planChanged = verdict.planChanged();
	}

	/** 이 점검에서 해당 파라미터 세트의 결과. 남아 있지 않으면 비어 있다. */
	public Optional<VariantResult> variantResult(int number) {
		return variants == null ? Optional.empty()
				: variants.stream().filter(result -> result.variant() == number).findFirst();
	}

	static class VariantsColumn extends JsonColumn<List<VariantResult>> {

		VariantsColumn() {
			super(new TypeReference<>() {
			});
		}

	}

}
