package com.querysentinel.diagnose;

import com.querysentinel.advisor.StaticReview;
import com.querysentinel.measure.IndexInfo;
import com.querysentinel.measure.TableInfo;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** JPA 엔티티 소스에서 테이블과 컬럼, 연관 관계를 읽는다. 이름은 Spring Boot의 기본 규칙(스네이크 케이스)을 따른다. */
final class JpaModel {

	/**
	 * @param column 값을 담는 컬럼. 컬렉션이면 null
	 * @param target 연관된 엔티티 이름. 연관이 아니면 null
	 * @param foreignColumn 일대다일 때 상대 테이블에서 이쪽을 가리키는 컬럼. 알 수 없으면 null
	 */
	record Property(String name, String column, String type, String target, String foreignColumn) {
	}

	static final class Entity {

		final String name;

		String table;

		String id;

		final Map<String, Property> properties = new LinkedHashMap<>();

		final List<IndexInfo> indexes = new ArrayList<>();

		private Entity(String name) {
			this.name = name;
		}

	}

	/** @param body 클래스 본문. Kotlin은 생성자의 프로퍼티도 함께 둔다 */
	private record Source(String kind, String name, String parent, String annotations, String body) {
	}

	private static final Pattern CLASS = Pattern.compile(
			"@(Entity|MappedSuperclass|Embeddable)\\b((?:(?!(?<!\\.)\\bclass\\b|\\brecord\\b)[\\s\\S]){0,4000}?)\\b(?<!\\.)(?:class|record)\\s+(\\w+)");

	private static final Pattern FIELD = Pattern.compile(
			"^((?:(?:private|protected|public|final|open|override|lateinit|internal)\\s+)*)(?:(?:val|var)\\s+(\\w+)\\s*:\\s*([\\w.<>?, ]+)|([\\w.]+(?:<[\\w.<>?, ]+>)?(?:\\[])?)\\s+(\\w+))\\s*(?:[=;,].*)?$",
			Pattern.DOTALL);

	private static final Pattern TO_ONE = Pattern.compile("@(?:ManyToOne|OneToOne)\\b");

	private static final Pattern COLLECTION = Pattern.compile("@(?:OneToMany|ManyToMany|ElementCollection)\\b");

	private static final Pattern MAPPED_BY = Pattern.compile("mappedBy\\s*=\\s*\"(\\w+)\"");

	private static final Pattern INDEX = Pattern.compile("@?Index\\s*\\(");

	private static final Pattern UNIQUE = Pattern.compile("UniqueConstraint\\s*\\(");

	private static final Pattern NAME = Pattern.compile("(?<!\\w)name\\s*=\\s*\"([^\"]+)\"");

	private static final int MAX_DEPTH = 8;

	/** 초깃값을 뺀 필드 선언이 이보다 길 일은 없다. FIELD가 긴 입력에서 느려지거나 스택이 넘치는 것을 막는다 */
	private static final int MAX_DECLARATION = 500;

	private final Map<String, Source> sources = new HashMap<>();

	private final Map<String, Entity> entities = new LinkedHashMap<>();

	JpaModel(List<SourceFile> files) {
		for (SourceFile file : files) {
			if (file.hasExtension("java", "kt") && file.text().contains("persistence")) {
				read(JavaText.withoutComments(file.text()));
			}
		}
		sources.values().stream().filter(source -> source.kind().equals("Entity")).forEach(this::build);
		sources.values().stream().filter(source -> source.kind().equals("Entity")).forEach(this::indexes);
	}

	Entity entity(String name) {
		return entities.get(name);
	}

	boolean isEmpty() {
		return entities.isEmpty();
	}

	private void read(String text) {
		int[] closings = JavaText.closings(text);
		Matcher found = CLASS.matcher(text);
		int from = 0;
		while (found.find(from)) {
			from = found.end();
			int at = found.end();
			StringBuilder body = new StringBuilder();
			StringBuilder header = new StringBuilder();
			while (at < text.length() && text.charAt(at) != '{' && text.charAt(at) != ';') {
				if (text.charAt(at) == '(') {
					int end = closings[at];
					if (end < 0) {
						break;
					}
					if (body.isEmpty()) {
						SqlScript.items(text.substring(at + 1, end)).forEach(parameter -> body.append(parameter).append(";\n"));
					}
					at = end;
				}
				header.append(text.charAt(at++));
			}
			int end = at < text.length() && text.charAt(at) == '{' ? closings[at] : -1;
			if (end > 0) {
				body.append(text, at + 1, end);
			}
			Matcher parent = Pattern.compile("(?:extends\\s+|:\\s*)(\\w+)").matcher(header);
			sources.put(found.group(3), new Source(found.group(1), found.group(3), parent.find() ? parent.group(1) : null,
					found.group(2), body.toString()));
		}
	}

	private Entity build(Source source) {
		Entity known = entities.get(source.name());
		if (known != null) {
			return known;
		}
		Entity entity = new Entity(source.name());
		entities.put(source.name(), entity);
		Source parent = sources.get(source.parent());
		Matcher table = Pattern.compile("@Table\\s*\\(").matcher(source.annotations());
		String named = table.find() ? name(source.annotations().substring(table.start()).replaceFirst("(?s)\\b(indexes|uniqueConstraints)\\b.*", "")) : null;
		entity.table = parent != null && parent.kind().equals("Entity") && parent != source ? build(parent).table
				: snake(named == null ? source.name() : named);
		properties(entity, source, "", "", 0);
		return entity;
	}

	private void properties(Entity entity, Source source, String prefix, String columnPrefix, int depth) {
		if (depth > MAX_DEPTH) {
			return;
		}
		if (sources.containsKey(source.parent())) {
			properties(entity, sources.get(source.parent()), prefix, columnPrefix, depth + 1);
		}
		for (String member : members(source.body())) {
			int plainFrom = annotationsEnd(member);
			String annotations = member.substring(0, plainFrom);
			String declaration = member.substring(plainFrom).strip();
			int initializer = declaration.indexOf('=');
			declaration = initializer < 0 ? declaration : declaration.substring(0, initializer + 1);
			if (declaration.length() > MAX_DECLARATION) {
				continue;
			}
			Matcher field = FIELD.matcher(declaration);
			if (!field.matches() || annotations.contains("@Transient") || member.contains(" static ") || member.startsWith("static ")) {
				continue;
			}
			String name = field.group(2) == null ? field.group(5) : field.group(2);
			String type = (field.group(2) == null ? field.group(4) : field.group(3)).replace("?", "").strip();
			add(entity, prefix, columnPrefix, name, type, annotations, depth);
		}
	}

	private void add(Entity entity, String prefix, String columnPrefix, String name, String type, String annotations, int depth) {
		String path = prefix + name;
		if (COLLECTION.matcher(annotations).find()) {
			Matcher element = Pattern.compile("<\\s*(?:\\w+\\s*,\\s*)?(?:out\\s+)?(\\w+)\\s*>").matcher(type);
			Matcher mappedBy = MAPPED_BY.matcher(annotations);
			String target = element.find() && annotations.contains("@OneToMany") ? element.group(1) : null;
			String foreign = mappedBy.find() ? "mappedBy:" + mappedBy.group(1)
					: annotations.contains("@JoinColumn") ? snakeOrNull(name(annotations)) : null;
			entity.properties.put(path, new Property(path, null, null, target, foreign));
			return;
		}
		if (TO_ONE.matcher(annotations).find()) {
			boolean owner = !MAPPED_BY.matcher(annotations).find();
			String join = annotations.contains("@JoinColumn") ? name(annotations.substring(annotations.indexOf("@JoinColumn"))) : null;
			String column = owner ? columnPrefix + snake(join == null ? name + "Id" : join) : null;
			entity.properties.put(path, new Property(path, column, "bigint", type, null));
			if (owner) {
				entity.indexes.add(new IndexInfo(entity.table, "fk_" + column, annotations.contains("@OneToOne"), List.of(column)));
			}
			return;
		}
		Source embedded = sources.get(type);
		if (embedded != null && embedded.kind().equals("Embeddable")) {
			properties(entity, embedded, path + ".", columnPrefix, depth + 1);
			return;
		}
		String named = annotations.contains("@Column") ? name(annotations.substring(annotations.indexOf("@Column"))) : null;
		String column = columnPrefix + snake(named == null ? name : named);
		entity.properties.put(path, new Property(path, column, type(type, annotations), null, null));
		if (annotations.matches("(?s).*@Id\\b.*")) {
			entity.id = path;
			entity.indexes.add(new IndexInfo(entity.table, "PRIMARY", true, List.of(column)));
		}
		else if (annotations.matches("(?s).*\\bunique\\s*=\\s*true.*")) {
			entity.indexes.add(new IndexInfo(entity.table, "uk_" + column, true, List.of(column)));
		}
	}

	/** {@code @Table}에 적은 인덱스. 컬럼을 모두 읽은 뒤라야 이름을 맞출 수 있다. */
	private void indexes(Source source) {
		Entity entity = entities.get(source.name());
		for (Pattern kind : List.of(INDEX, UNIQUE)) {
			Matcher found = kind.matcher(source.annotations());
			while (found.find()) {
				int end = JavaText.closing(source.annotations(), found.end() - 1);
				if (end < 0) {
					continue;
				}
				String arguments = source.annotations().substring(found.end(), end);
				Matcher list = Pattern.compile("(?:columnList|columnNames)\\s*=\\s*[{\\[]?\\s*((?:\"[^\"]*\"\\s*,?\\s*)+)").matcher(arguments);
				if (list.find()) {
					List<String> columns = java.util.Arrays.stream(list.group(1).replace("\"", "").split(","))
						.map(String::strip)
						.filter(column -> !column.isEmpty())
						.map(column -> {
							String[] parts = column.split("\\s+");
							return snake(parts[0]) + (parts.length > 1 && parts[1].equalsIgnoreCase("DESC") ? " DESC" : "");
						})
						.toList();
					String name = name(arguments);
					entity.indexes.add(new IndexInfo(entity.table, name == null ? "idx_" + String.join("_", columns) : name,
							kind == UNIQUE || arguments.matches("(?s).*\\bunique\\s*=\\s*true.*"), columns));
				}
			}
		}
	}

	/** 같은 테이블에 저장하는 상속 엔티티는 하나로 합친다. */
	Map<String, TableInfo> tables() {
		Map<String, TableInfo> tables = new LinkedHashMap<>();
		for (Entity entity : entities.values()) {
			TableInfo table = tables.computeIfAbsent(entity.table,
					name -> new TableInfo(name, StaticReview.UNKNOWN_ROWS, new LinkedHashMap<>(), new ArrayList<>()));
			entity.properties.values()
				.stream()
				.filter(property -> property.column() != null)
				.forEach(property -> table.columns().putIfAbsent(property.column(), property.type()));
			entity.indexes.stream().filter(index -> !table.indexes().contains(index)).forEach(table.indexes()::add);
		}
		return tables;
	}

	/** 클래스 본문에서 필드 선언만 나눈다. 메서드와 안쪽 클래스는 뺀다. */
	private static List<String> members(String body) {
		List<String> members = new ArrayList<>();
		int from = 0;
		for (int i = 0; i < body.length(); i++) {
			char c = body.charAt(i);
			if (c == '(') {
				int end = JavaText.closing(body, i);
				i = end < 0 ? body.length() : end;
			}
			else if (c == '{') {
				int end = JavaText.closing(body, i);
				i = end < 0 ? body.length() : end;
				from = i + 1;
			}
			else if (c == ';' || c == '\n' && body.substring(Math.max(from, body.lastIndexOf('\n', i - 1) + 1), i).matches("(?s).*\\b(?:val|var)\\s+\\w+\\s*:[^\\n]+")) {
				members.add(body.substring(from, i).strip());
				from = i + 1;
			}
		}
		return members;
	}

	private static int annotationsEnd(String member) {
		int at = 0;
		Matcher annotation = Pattern.compile("\\s*@[\\w.:]+\\s*").matcher(member);
		while (annotation.region(at, member.length()).lookingAt()) {
			at = annotation.end();
			if (at < member.length() && member.charAt(at) == '(') {
				int end = JavaText.closing(member, at);
				at = end < 0 ? member.length() : end + 1;
			}
		}
		return at;
	}

	private static String name(String annotation) {
		Matcher name = NAME.matcher(annotation);
		return name.find() ? name.group(1).replace("`", "") : null;
	}

	private static String snakeOrNull(String name) {
		return name == null ? null : snake(name);
	}

	/** Spring Boot의 CamelCaseToUnderscoresNamingStrategy와 같은 규칙 */
	static String snake(String name) {
		return name.replaceAll("(?<=[a-z0-9])([A-Z])(?=[a-z0-9])", "_$1").toLowerCase(Locale.ROOT);
	}

	private static String type(String type, String annotations) {
		Matcher defined = Pattern.compile("columnDefinition\\s*=\\s*\"\\s*(\\w+)", Pattern.CASE_INSENSITIVE).matcher(annotations);
		if (defined.find()) {
			return defined.group(1).toLowerCase(Locale.ROOT);
		}
		if (annotations.contains("@Lob")) {
			return type.equals("String") ? "longtext" : "longblob";
		}
		return switch (type) {
			case "Long", "long" -> "bigint";
			case "Integer", "int", "Int" -> "int";
			case "Short", "short", "Byte", "byte" -> "smallint";
			case "Boolean", "boolean" -> "bit";
			case "Double", "double", "Float", "float" -> "double";
			case "BigDecimal" -> "decimal";
			case "LocalDate" -> "date";
			case "LocalDateTime", "Instant", "ZonedDateTime", "OffsetDateTime", "Date" -> "datetime";
			case "LocalTime" -> "time";
			case "UUID" -> "binary";
			default -> "varchar";
		};
	}

}
