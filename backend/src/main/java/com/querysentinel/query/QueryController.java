package com.querysentinel.query;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.validation.Valid;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/queries")
class QueryController {

	private final QueryService service;

	QueryController(QueryService service) {
		this.service = service;
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	QueryResponse register(@Valid @RequestBody RegisterRequest request) {
		List<Object> params = request.params() == null ? List.of() : request.params();
		return QueryResponse.from(service.register(request.name(), request.sql(), params));
	}

	@GetMapping
	List<QueryResponse> list() {
		return service.findAll().stream().map(QueryResponse::from).toList();
	}

	@GetMapping("/{id}")
	QueryResponse get(@PathVariable long id) {
		return QueryResponse.from(service.get(id));
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@PathVariable long id) {
		service.deactivate(id);
	}

	record RegisterRequest(@NotBlank @Size(max = 100) String name, @NotBlank @Size(max = 20000) String sql,
			List<Object> params) {
	}

	record QueryResponse(long id, String name, String sql, List<Object> params, String executableSql,
			LocalDateTime createdAt) {

		static QueryResponse from(MonitoredQuery query) {
			return new QueryResponse(query.getId(), query.getName(), query.getSqlText(), query.getParams(),
					query.getExecutableSql(), query.getCreatedAt());
		}

	}

}
