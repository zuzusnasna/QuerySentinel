package com.querysentinel.diagnose;

import com.querysentinel.diagnose.JpaModel.Entity;
import com.querysentinel.diagnose.JpaModel.Property;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 단순한 JPQL을 SQL로 바꾼다. 뜻을 확실히 알 수 없으면 바꾸지 않는다. */
final class JpqlConverter {

	private static final Pattern UNSUPPORTED = Pattern
		.compile("\\bMEMBER\\s+OF\\b|\\bIS\\s+(NOT\\s+)?EMPTY\\b|(?<![\\w.])(TREAT|TYPE|SIZE|KEY|VALUE|ENTRY|INDEX)\\s*\\(", Pattern.CASE_INSENSITIVE);

	private static final Pattern SOURCE = Pattern.compile(
			"\\b(FROM|JOIN)\\s+(FETCH\\s+)?([\\w.]+)(?:\\s+(?:AS\\s+)?(?!(?:WHERE|JOIN|LEFT|INNER|RIGHT|CROSS|ON|WITH|ORDER|GROUP|HAVING|FETCH|SET)\\b)(\\w+))?",
			Pattern.CASE_INSENSITIVE);

	/** {@code FROM A a, B b}의 뒤쪽 엔티티 */
	private static final Pattern NEXT_SOURCE = Pattern.compile(",\\s*((?:[a-z_]\\w*\\.)*+[A-Z]\\w*)\\s+(?:(?i:AS)\\s+)?(\\w+)(?=\\s*(?:,|\\)|$)|\\s+(?i:WHERE|JOIN|LEFT|INNER|ORDER|GROUP)\\b)");

	private static final Pattern PATH = Pattern.compile("(?<![\\w.'])([A-Za-z_]\\w*)((?:\\.\\w+)+)");

	private static final Pattern CONSTRUCTOR = Pattern.compile("\\bnew\\s+[\\w.]+\\s*\\(", Pattern.CASE_INSENSITIVE);

	private static final Pattern ENUM = Pattern.compile("(?<![\\w.])(?:[a-z_]\\w*\\.)+[A-Z]\\w*(?:\\.\\w+)+|(?<![\\w.])[A-Z]\\w*\\.[A-Z_][A-Z0-9_]*\\b");

	/** 더 긴 JPQL은 단순하지 않다. 정규식의 반복 묶음이 스택을 넘치게 하는 것도 막는다 */
	private static final int MAX_LENGTH = 4_000;

	/** 이미 컬럼 이름으로 바꾼 곳의 표시. 속성으로 다시 해석하지 않는다 */
	private static final String CONVERTED = "\u0001";

	/** FROM 절의 끝을 찾을 때 지나가며 보는 것. 따옴표 안은 건너뛴다 */
	private static final Pattern CLAUSE = Pattern.compile("'[^']*'|\\(|\\)|\\b(?:WHERE|GROUP\\s+BY|HAVING|ORDER\\s+BY)\\b",
			Pattern.CASE_INSENSITIVE);

	private final JpaModel model;

	private final Map<String, Entity> aliases = new LinkedHashMap<>();

	/** 경로를 따라가며 저절로 생긴 조인. "별칭.경로" → 조인한 별칭 */
	private final Map<String, String> implicit = new HashMap<>();

	/** 원래 쿼리에 적은 별칭 → 그 별칭이 있는 FROM 절에 붙일 조인 */
	private final Map<String, StringBuilder> joins = new LinkedHashMap<>();

	/** 저절로 생긴 별칭 → 그 시작이 된 별칭 */
	private final Map<String, String> roots = new HashMap<>();

	private JpqlConverter(JpaModel model) {
		this.model = model;
	}

	static Optional<String> convert(String jpql, JpaModel model) {
		if (jpql.length() > MAX_LENGTH) {
			return Optional.empty();
		}
		String query = Placeholders.normalize(jpql.replaceAll("#\\{#entityName}", "§"));
		if (UNSUPPORTED.matcher(query).find() || query.contains("§")) {
			return Optional.empty();
		}
		return Optional.ofNullable(new JpqlConverter(model).convert(query));
	}

	private String convert(String query) {
		String sql = ENUM.matcher(constructor(query)).replaceAll(found -> "'" + found.group().substring(found.group().lastIndexOf('.') + 1) + "'");
		if (sql.regionMatches(true, 0, "FROM", 0, 4)) {
			sql = "SELECT * " + sql;
		}
		sql = NEXT_SOURCE.matcher(sql).replaceAll(found -> model.entity(found.group(1).substring(found.group(1).lastIndexOf('.') + 1)) == null ? Matcher.quoteReplacement(found.group())
				: " CROSS JOIN " + found.group(1) + " " + found.group(2));
		Matcher source = SOURCE.matcher(sql);
		StringBuilder replaced = new StringBuilder();
		while (source.find()) {
			String converted = source(source);
			if (converted == null) {
				return null;
			}
			source.appendReplacement(replaced, Matcher.quoteReplacement(converted));
		}
		source.appendTail(replaced);
		Matcher path = PATH.matcher(replaced);
		StringBuilder resolved = new StringBuilder();
		while (path.find()) {
			Entity entity = aliases.get(path.group(1).toLowerCase(Locale.ROOT));
			String column = entity == null ? path.group() : column(path.group(1), entity, path.group(2).substring(1));
			if (column == null) {
				return null;
			}
			path.appendReplacement(resolved, Matcher.quoteReplacement(column));
		}
		path.appendTail(resolved);
		return withImplicitJoins(entities(resolved.toString().replace(CONVERTED, "")));
	}

	/** {@code SELECT new Dto(a, b)}는 값을 읽는 방식만 다르다. */
	private static String constructor(String query) {
		Matcher constructor = CONSTRUCTOR.matcher(query);
		if (!constructor.find()) {
			return query;
		}
		int end = SqlScript.closing(query, constructor.end() - 1);
		return end < 0 ? query
				: query.substring(0, constructor.start()) + query.substring(constructor.end(), end) + query.substring(end + 1);
	}

	private String source(Matcher source) {
		String alias = source.group(4) == null ? "e" + aliases.size() : source.group(4);
		String[] path = source.group(3).split("\\.", 2);
		Entity from = aliases.get(path[0].toLowerCase(Locale.ROOT));
		if (path.length == 1 || from == null) {
			Entity entity = model.entity(source.group(3).substring(source.group(3).lastIndexOf('.') + 1));
			if (entity == null) {
				return null;
			}
			aliases.put(alias.toLowerCase(Locale.ROOT), entity);
			return source.group(1) + " " + entity.table + " " + alias;
		}
		Property property = from.properties.get(path[1]);
		Entity target = property == null || property.target() == null ? null : model.entity(property.target());
		String on = target == null ? null : joinCondition(path[0], from, property, alias, target);
		if (on == null) {
			return null;
		}
		aliases.put(alias.toLowerCase(Locale.ROOT), target);
		return source.group(1) + " " + target.table + " " + alias + " ON " + on.replace(".", "." + CONVERTED);
	}

	private static String joinCondition(String alias, Entity from, Property property, String joined, Entity target) {
		if (property.column() != null) {
			return target.id == null ? null
					: alias + "." + property.column() + " = " + joined + "." + target.properties.get(target.id).column();
		}
		String foreign = property.foreignColumn();
		if (foreign != null && foreign.startsWith("mappedBy:")) {
			Property owner = target.properties.get(foreign.substring("mappedBy:".length()));
			foreign = owner == null ? null : owner.column();
		}
		return foreign == null || from.id == null ? null
				: joined + "." + foreign + " = " + alias + "." + from.properties.get(from.id).column();
	}

	private String column(String alias, Entity entity, String path) {
		Property property = entity.properties.get(path);
		if (property != null) {
			return property.column() == null ? null : alias + "." + property.column();
		}
		for (int dot = path.indexOf('.'); dot > 0; dot = path.indexOf('.', dot + 1)) {
			Property head = entity.properties.get(path.substring(0, dot));
			Entity target = head == null || head.target() == null || head.column() == null ? null : model.entity(head.target());
			if (target == null) {
				continue;
			}
			String rest = path.substring(dot + 1);
			if (rest.equals(target.id)) {
				return alias + "." + head.column();
			}
			String joined = implicit.computeIfAbsent(alias + "." + head.name(), key -> {
				String name = alias + "_" + head.name().replace('.', '_');
				String root = roots.getOrDefault(alias, alias);
				roots.put(name, root);
				joins.computeIfAbsent(root, each -> new StringBuilder())
					.append(" JOIN ").append(target.table).append(' ').append(name).append(" ON ")
					.append(joinCondition(alias, entity, head, name, target));
				return name;
			});
			return column(joined, target, rest);
		}
		return null;
	}

	/** 엔티티 자체를 고르거나 세는 것을 컬럼으로 바꾼다. */
	private String entities(String sql) {
		String result = sql;
		for (Map.Entry<String, Entity> alias : aliases.entrySet()) {
			Entity entity = alias.getValue();
			String id = entity.id == null ? "*" : alias.getKey() + "." + entity.properties.get(entity.id).column();
			String name = Pattern.quote(alias.getKey());
			result = result.replaceAll("(?i)(\\bCOUNT\\s*\\(\\s*(?:DISTINCT\\s+)?)" + name + "\\s*\\)", "$1" + id + ")")
				.replaceAll("(?i)^(SELECT\\s+(?:DISTINCT\\s+)?)" + name + "(?=\\s|,)", "$1" + alias.getKey() + ".*")
				.replaceAll("(?i)(?<![\\w.])" + name + "\\s*(=|IN\\b)\\s*(?=\\?|\\()", id + " $1 ")
				.replaceAll("(?i)(=\\s*)" + name + "(?![\\w.])", "$1" + id);
		}
		return result;
	}

	/** 조인은 별칭을 선언한 FROM 절의 끝에 붙인다. 서브쿼리의 별칭이면 서브쿼리 안이다. */
	private String withImplicitJoins(String sql) {
		String result = sql;
		for (Map.Entry<String, StringBuilder> join : joins.entrySet()) {
			Matcher declared = Pattern.compile("\\b(?:FROM|JOIN)\\s+\\w+\\s+" + Pattern.quote(join.getKey()) + "\\b",
					Pattern.CASE_INSENSITIVE).matcher(result);
			if (!declared.find()) {
				return null;
			}
			int at = clauseEnd(result, declared.end());
			result = result.substring(0, at).stripTrailing() + join.getValue() + (at < result.length() && result.charAt(at) != ')' ? " " : "")
					+ result.substring(at);
		}
		return result;
	}

	private static int clauseEnd(String sql, int from) {
		Matcher next = CLAUSE.matcher(sql).region(from, sql.length());
		int depth = 0;
		while (next.find()) {
			String found = next.group();
			if (found.equals("(")) {
				depth++;
			}
			else if (found.equals(")")) {
				if (depth-- == 0) {
					return next.start();
				}
			}
			else if (depth == 0 && found.charAt(0) != '\'') {
				return next.start();
			}
		}
		return sql.length();
	}

}
