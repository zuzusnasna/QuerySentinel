package com.querysentinel.measure;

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
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import tools.jackson.core.type.TypeReference;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Measurement {

	public enum Kind {

		BASELINE, CURRENT, SANDBOX_BEFORE, SANDBOX_AFTER

	}

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private Long queryId;

	/** 몇 번째 파라미터 세트로 쟀는지 */
	private int variant;

	@Enumerated(EnumType.STRING)
	@JdbcTypeCode(SqlTypes.VARCHAR)
	private Kind kind;

	/** 실행 시간 중앙값 */
	private double execTimeMs;

	/** 반복 측정이 흔들린 범위. 이 값을 저장하기 전의 측정은 null */
	private Double minTimeMs;

	private Double maxTimeMs;

	private long rowsExamined;

	private long rowsReturned;

	@Convert(converter = PlanColumn.class)
	@Column(columnDefinition = "longtext")
	private List<PlanRow> plan;

	/** EXPLAIN ANALYZE 출력. 실행하지 못하면 null */
	@Column(columnDefinition = "longtext")
	private String analyzeTree;

	/** 측정 시점에 있던 인덱스. 나중에 사라진 인덱스를 찾는 데 쓴다. */
	@Convert(converter = IndexesColumn.class)
	@Column(columnDefinition = "longtext")
	private List<IndexInfo> indexes;

	private int sampleCount;

	private LocalDateTime measuredAt = LocalDateTime.now();

	public Measurement(Long queryId, Kind kind, MeasuredValues values) {
		this(queryId, 0, kind, values);
	}

	public Measurement(Long queryId, int variant, Kind kind, MeasuredValues values) {
		this.queryId = queryId;
		this.variant = variant;
		this.kind = kind;
		this.execTimeMs = values.execTimeMs();
		this.minTimeMs = values.minTimeMs();
		this.maxTimeMs = values.maxTimeMs();
		this.rowsExamined = values.rowsExamined();
		this.rowsReturned = values.rowsReturned();
		this.plan = values.plan();
		this.analyzeTree = values.analyzeTree();
		this.indexes = values.indexes();
		this.sampleCount = values.sampleCount();
	}

	static class PlanColumn extends JsonColumn<List<PlanRow>> {

		PlanColumn() {
			super(new TypeReference<>() {
			});
		}

	}

	static class IndexesColumn extends JsonColumn<List<IndexInfo>> {

		IndexesColumn() {
			super(new TypeReference<>() {
			});
		}

	}

	/** 이 측정이 기준보다 몇 배의 행을 읽었는지. 한쪽이라도 행을 일부만 셌으면 비교할 수 없어 null */
	public Double rowsRatioTo(Measurement baseline) {
		return isRowsPartial() || baseline.isRowsPartial() ? null
				: (double) rowsExamined / Math.max(baseline.rowsExamined, 1);
	}

	/** MySQL 8.4는 파생 테이블(FROM 절 서브쿼리, LATERAL, CTE)을 만들며 읽은 행을 ROWS_EXAMINED에 넣지 않는다. */
	public boolean isRowsPartial() {
		return plan.stream().anyMatch(row -> row.selectType() != null && row.selectType().endsWith("DERIVED"));
	}

}
