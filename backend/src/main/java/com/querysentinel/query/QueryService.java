package com.querysentinel.query;

import com.querysentinel.common.ApiException;
import com.querysentinel.common.QsProperties;
import com.querysentinel.common.SqlDatabase;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class QueryService {

	private final MonitoredQueryRepository repository;

	private final SqlDatabase targetDatabase;

	private final String targetSchema;

	QueryService(MonitoredQueryRepository repository, SqlDatabase targetDatabase, QsProperties properties) {
		this.repository = repository;
		this.targetDatabase = targetDatabase;
		this.targetSchema = properties.target().schema();
	}

	public MonitoredQuery register(String name, String sql, List<Object> params) {
		String trimmedName = name.strip();
		if (repository.existsByNameAndActiveTrue(trimmedName)) {
			throw ApiException.conflict("같은 이름의 쿼리가 이미 있습니다: " + trimmedName);
		}
		String executable;
		try {
			executable = SelectParser.parse(SqlText.bind(sql, params)).sql();
		}
		catch (InvalidSqlException e) {
			throw ApiException.badRequest(e.getMessage());
		}
		explainOnTarget(executable);
		return repository.save(new MonitoredQuery(trimmedName, sql.strip(), params, executable));
	}

	public List<MonitoredQuery> findAll() {
		return repository.findByActiveTrueOrderById();
	}

	public MonitoredQuery get(long id) {
		return repository.findByIdAndActiveTrue(id)
			.orElseThrow(() -> ApiException.notFound("쿼리를 찾을 수 없습니다: " + id));
	}

	/** 삭제한 쿼리의 지난 기록을 읽을 때 쓴다. */
	public MonitoredQuery getIncludingInactive(long id) {
		return repository.findById(id).orElseThrow(() -> ApiException.notFound("쿼리를 찾을 수 없습니다: " + id));
	}

	@Transactional
	public void deactivate(long id) {
		get(id).deactivate();
	}

	/** 없는 테이블이나 컬럼은 측정 때가 아니라 등록할 때 알려준다. */
	private void explainOnTarget(String sql) {
		try (Connection connection = targetDatabase.open(); Statement statement = connection.createStatement()) {
			connection.setCatalog(targetSchema);
			statement.setQueryTimeout(10);
			statement.execute("EXPLAIN " + sql);
		}
		catch (SQLException e) {
			throw ApiException.badRequest("대상 DB에서 실행할 수 없는 쿼리입니다: " + e.getMessage());
		}
	}

}
