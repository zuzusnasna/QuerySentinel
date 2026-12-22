package com.querysentinel.query;

import com.querysentinel.common.JsonColumn;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.LocalDateTime;
import java.util.List;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import tools.jackson.core.type.TypeReference;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MonitoredQuery {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private String name;

	@Column(columnDefinition = "longtext")
	private String sqlText;

	@Convert(converter = ParamsColumn.class)
	@Column(columnDefinition = "longtext")
	private List<Object> params;

	/** 파라미터를 채운, 실제로 측정하는 SQL */
	@Column(columnDefinition = "longtext")
	private String executableSql;

	private boolean active = true;

	private LocalDateTime createdAt = LocalDateTime.now();

	public MonitoredQuery(String name, String sqlText, List<Object> params, String executableSql) {
		this.name = name;
		this.sqlText = sqlText;
		this.params = params;
		this.executableSql = executableSql;
	}

	void deactivate() {
		this.active = false;
	}

	static class ParamsColumn extends JsonColumn<List<Object>> {

		ParamsColumn() {
			super(new TypeReference<>() {
			});
		}

	}

}
