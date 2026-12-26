package com.querysentinel.diagnose;

import com.querysentinel.diagnose.JpaModel.Entity;
import com.querysentinel.diagnose.JpaModel.Property;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Spring Data의 {@code findByStatusOrderByCreatedAtDesc} 같은 메서드 이름을 SQL로 바꾼다. */
final class DerivedQuery {

	private static final Pattern METHOD = Pattern.compile("(find|read|get|query|search|stream|count|exists)(\\w*?)By([A-Z]\\w*)");

	/** 긴 것부터 맞춰야 GreaterThanEqual을 GreaterThan으로 읽지 않는다. 컬럼 자리는 %s */
	private static final Map<String, String> OPERATORS = new LinkedHashMap<>();
	static {
		OPERATORS.put("IsNotNull", "%s IS NOT NULL");
		OPERATORS.put("NotNull", "%s IS NOT NULL");
		OPERATORS.put("IsNull", "%s IS NULL");
		OPERATORS.put("Null", "%s IS NULL");
		OPERATORS.put("GreaterThanEqual", "%s >= ?");
		OPERATORS.put("LessThanEqual", "%s <= ?");
		OPERATORS.put("GreaterThan", "%s > ?");
		OPERATORS.put("LessThan", "%s < ?");
		OPERATORS.put("Before", "%s < ?");
		OPERATORS.put("After", "%s > ?");
		OPERATORS.put("Between", "%s BETWEEN ? AND ?");
		OPERATORS.put("NotContaining", "%s NOT LIKE '%%?%%'");
		OPERATORS.put("Containing", "%s LIKE '%%?%%'");
		OPERATORS.put("Contains", "%s LIKE '%%?%%'");
		OPERATORS.put("StartingWith", "%s LIKE ?");
		OPERATORS.put("StartsWith", "%s LIKE ?");
		OPERATORS.put("EndingWith", "%s LIKE '%%?'");
		OPERATORS.put("EndsWith", "%s LIKE '%%?'");
		OPERATORS.put("NotLike", "%s NOT LIKE ?");
		OPERATORS.put("Like", "%s LIKE ?");
		OPERATORS.put("NotIn", "%s NOT IN (?)");
		OPERATORS.put("In", "%s IN (?)");
		OPERATORS.put("IsTrue", "%s = TRUE");
		OPERATORS.put("True", "%s = TRUE");
		OPERATORS.put("IsFalse", "%s = FALSE");
		OPERATORS.put("False", "%s = FALSE");
		OPERATORS.put("IsNot", "%s <> ?");
		OPERATORS.put("Not", "%s <> ?");
		OPERATORS.put("Equals", "%s = ?");
		OPERATORS.put("Is", "%s = ?");
	}

	private final JpaModel model;

	private final Entity entity;

	private final Map<String, String> joins = new LinkedHashMap<>();

	private DerivedQuery(JpaModel model, Entity entity) {
		this.model = model;
		this.entity = entity;
	}

	/** @param parameters 메서드의 파라미터 목록. Pageable이면 쪽을 나눈다 */
	static Optional<String> convert(String method, String parameters, Entity entity, JpaModel model) {
		Matcher matcher = METHOD.matcher(method);
		return matcher.matches() ? Optional.ofNullable(new DerivedQuery(model, entity).convert(matcher, parameters))
				: Optional.empty();
	}

	private String convert(Matcher method, String parameters) {
		String[] parts = method.group(3).replaceFirst("All(IgnoreCase|IgnoringCase)", "").split("OrderBy", 2);
		boolean ignoreCase = method.group(3).matches(".*AllIgnor(e|ing)Case.*");
		List<String> either = new ArrayList<>();
		// findAllByOrderByIdDesc처럼 조건 없이 정렬만 하기도 한다
		for (String branch : parts[0].isEmpty() ? new String[0] : parts[0].split("Or(?=[A-Z])")) {
			List<String> all = new ArrayList<>();
			for (String part : branch.split("And(?=[A-Z])")) {
				String condition = condition(part, ignoreCase);
				if (condition == null) {
					return null;
				}
				all.add(condition);
			}
			either.add(String.join(" AND ", all));
		}
		String order = "";
		if (parts.length == 2) {
			order = order(parts[1]);
			if (order == null) {
				return null;
			}
		}
		String where = (joins.isEmpty() ? "" : String.join("", joins.values())) + (either.isEmpty() ? "" : " WHERE " + String.join(" OR ", either));
		String from = " FROM " + entity.table + (joins.isEmpty() ? "" : " t") + where;
		String sql = switch (method.group(1)) {
			case "count" -> "SELECT COUNT(*)" + from;
			case "exists" -> "SELECT 1" + from + " LIMIT 1";
			default -> "SELECT " + (joins.isEmpty() ? "*" : "t.*") + from + order + limit(method.group(2), parameters);
		};
		return joins.isEmpty() ? sql.replaceAll("\\bt\\.", "") : sql;
	}

	private static String limit(String subject, String parameters) {
		Matcher first = Pattern.compile("(?:First|Top)(\\d*)").matcher(subject);
		if (first.find()) {
			return " LIMIT " + (first.group(1).isEmpty() ? "1" : first.group(1));
		}
		return parameters.contains("Pageable") ? " LIMIT ? OFFSET ?" : parameters.matches("(?s).*\\bLimit\\b.*") ? " LIMIT ?" : "";
	}

	private String order(String text) {
		List<String> columns = new ArrayList<>();
		Matcher each = Pattern.compile("(.+?)(Asc|Desc)(?=[A-Z]|$)").matcher(text.matches(".*(Asc|Desc)$") ? text : text + "Asc");
		while (each.find()) {
			String column = column(each.group(1));
			if (column == null) {
				return null;
			}
			columns.add(column + (each.group(2).equals("Desc") ? " DESC" : ""));
		}
		return " ORDER BY " + String.join(", ", columns);
	}

	private String condition(String part, boolean allIgnoreCase) {
		String property = part.replaceFirst("Ignor(e|ing)Case$", "");
		boolean ignoreCase = allIgnoreCase || !property.equals(part);
		String column = column(property);
		String operator = "%s = ?";
		if (column == null) {
			for (Map.Entry<String, String> each : OPERATORS.entrySet()) {
				if (property.endsWith(each.getKey()) && property.length() > each.getKey().length()) {
					column = column(property.substring(0, property.length() - each.getKey().length()));
					operator = each.getValue();
					break;
				}
			}
		}
		return column == null ? null : String.format(operator, ignoreCase ? "UPPER(" + column + ")" : column);
	}

	/** 이름을 그대로 가진 속성이 없으면 연관을 따라 나눠 본다: UserEmail → user.email */
	private String column(String camel) {
		Property direct = property(entity, camel);
		if (direct != null) {
			return direct.column() == null ? null : "t." + direct.column();
		}
		for (int split = camel.length() - 1; split > 0; split--) {
			if (!Character.isUpperCase(camel.charAt(split)) && camel.charAt(split) != '_') {
				continue;
			}
			Property head = property(entity, camel.substring(0, split));
			Entity target = head == null || head.target() == null || head.column() == null ? null : model.entity(head.target());
			Property tail = target == null ? null : property(target, camel.substring(split).replaceFirst("^_", ""));
			if (tail == null || tail.column() == null) {
				continue;
			}
			if (tail.name().equals(target.id)) {
				return "t." + head.column();
			}
			if (target.id == null) {
				return null;
			}
			joins.putIfAbsent(head.name(), " JOIN " + target.table + " " + head.name() + " ON t." + head.column() + " = " + head.name() + "."
					+ target.properties.get(target.id).column());
			return head.name() + "." + tail.column();
		}
		return null;
	}

	/** 값 객체 안의 속성은 이름을 이어 쓴다: AddressCity → address.city */
	private static Property property(Entity entity, String camel) {
		return entity.properties.values()
			.stream()
			.filter(property -> property.name().replace(".", "").equalsIgnoreCase(camel.replace("_", "")))
			.findFirst()
			.orElse(null);
	}

}
