package com.querysentinel.judge;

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
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CheckResult {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long queryId;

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

	private LocalDateTime checkedAt = LocalDateTime.now();

	CheckResult(Long queryId, Long baselineId, Long currentId, Verdict verdict) {
		this.queryId = queryId;
		this.baselineId = baselineId;
		this.currentId = currentId;
		this.status = verdict.status();
		this.reasons = verdict.reasons();
		this.timeRatio = verdict.timeRatio();
		this.rowsRatio = verdict.rowsRatio();
		this.planChanged = verdict.planChanged();
	}

}
