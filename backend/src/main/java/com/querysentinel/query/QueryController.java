package com.querysentinel.query;

import com.querysentinel.audit.AuditLog;
import com.querysentinel.common.Engine;
import com.querysentinel.team.TeamDatabases;
import com.querysentinel.team.TeamId;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import jakarta.validation.Valid;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/queries")
class QueryController {

	private final QueryService service;

	private final TeamDatabases databases;

	QueryController(QueryService service, TeamDatabases databases) {
		this.databases = databases;
		this.service = service;
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	QueryResponse register(@TeamId long teamId, @Valid @RequestBody RegisterRequest request) {
		AuditLog.note(request.name());
		return QueryResponse.from(databases.engine(teamId), service.register(teamId, request.name(), request.sql(), request.paramSets()));
	}

	@GetMapping
	List<QueryResponse> list(@TeamId long teamId) {
		Engine engine = databases.engine(teamId);
		return service.findAll(teamId).stream().map(query -> QueryResponse.from(engine, query)).toList();
	}

	@GetMapping("/{id}")
	QueryResponse get(@TeamId long teamId, @PathVariable long id) {
		return QueryResponse.from(databases.engine(teamId), service.get(teamId, id));
	}

	@PutMapping("/{id}/settings")
	QueryResponse configure(@TeamId long teamId, @PathVariable long id, @Valid @RequestBody Settings request) {
		MonitoredQuery query = service.configure(teamId, id, request.warnMs(), request.failMs(), request.owner());
		AuditLog.note(query.getName() + " 경고 " + request.warnMs() + "ms, 실패 " + request.failMs() + "ms, 담당 " + query.getOwner());
		return QueryResponse.from(databases.engine(teamId), query);
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@TeamId long teamId, @PathVariable long id) {
		AuditLog.note(service.get(teamId, id).getName());
		service.deactivate(teamId, id);
	}

	record Settings(@Positive @Max(600_000) Double warnMs, @Positive @Max(600_000) Double failMs,
			@Size(max = 50) String owner) {
	}

	record RegisterRequest(@NotBlank @Size(max = 100) String name, @NotBlank @Size(max = 20000) String sql,
			List<Object> params, @Size(max = 4) List<List<Object>> moreParams) {

		/** params가 대표 세트이고, moreParams는 같은 쿼리를 추가로 재 볼 값이다. */
		List<List<Object>> paramSets() {
			List<List<Object>> sets = new ArrayList<>();
			sets.add(params == null ? List.of() : params);
			if (moreParams != null) {
				moreParams.forEach(set -> sets.add(set == null ? List.of() : set));
			}
			return sets;
		}

	}

	record QueryResponse(long id, String name, String sql, List<Object> params, String executableSql,
			int variantCount, Double warnMs, Double failMs, String owner, LocalDateTime createdAt) {

		static QueryResponse from(Engine engine, MonitoredQuery query) {
			return new QueryResponse(query.getId(), query.getName(), engine.write(query.getSqlText()), query.getParams(),
					engine.write(query.getExecutableSql()), query.variants().size(), query.getWarnMs(), query.getFailMs(),
					query.getOwner(), query.getCreatedAt());
		}

	}

}
