package com.querysentinel.diagnose;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/** MyBatis 매퍼 XML의 {@code <select>}를 읽는다. 동적 조건은 모두 들어간 경우로 본다. */
final class MyBatisScanner {

	private static final Pattern DOCTYPE = Pattern.compile("<!DOCTYPE[^<>\\[]*>");

	private static final Pattern SELECT = Pattern.compile("<select\\b[^<>]*?\\bid\\s*=\\s*[\"']([^\"'<>]*)[\"']");

	private static final int MAX_DEPTH = 30;

	/** include를 펼친 문장 하나와 전체의 상한(글자와 요소 수). 겹친 include는 기하급수로 커진다 */
	private static final int MAX_STATEMENT = 1_000_000;

	private static final int MAX_RENDERED = 5_000_000;

	private int total = MAX_RENDERED;

	private int left = MAX_STATEMENT;

	/** "네임스페이스.번호" → 재사용하는 조각 */
	private final Map<String, Element> fragments = new HashMap<>();

	private final Map<SourceFile, Element> mappers = new HashMap<>();

	private final List<SourceFile> order = new ArrayList<>();

	MyBatisScanner(List<SourceFile> files) {
		for (SourceFile file : files) {
			if (!file.hasExtension("xml") || !file.text().contains("<mapper")) {
				continue;
			}
			Element mapper = parse(file.text());
			if (mapper != null && mapper.getTagName().equals("mapper")) {
				mappers.put(file, mapper);
				order.add(file);
				elements(mapper, "sql")
					.forEach(sql -> fragments.put(mapper.getAttribute("namespace") + "." + sql.getAttribute("id"), sql));
			}
		}
	}

	List<FoundQuery> scan() {
		List<FoundQuery> found = new ArrayList<>();
		for (SourceFile file : order) {
			Element mapper = mappers.get(file);
			Map<String, Integer> offsets = new HashMap<>();
			SELECT.matcher(file.text()).results().forEach(tag -> offsets.putIfAbsent(tag.group(1), tag.start()));
			for (Element select : elements(mapper, "select")) {
				left = MAX_STATEMENT;
				String sql = render(select, mapper.getAttribute("namespace"), 0);
				// 상한을 넘은 문장은 잘린 채로 분석하지 않고 해석하지 못한 것으로 센다
				found.add(FoundQuery.inFile(left < 0 || total < 0 ? "" : sql, file, offsets.getOrDefault(select.getAttribute("id"), 0)));
			}
		}
		return found;
	}

	/** {@code @Select("<script>…</script>")}의 내용. 읽을 수 없으면 원문 그대로 */
	static String script(String xml) {
		Element script = parse(xml.strip());
		return script == null ? xml : new MyBatisScanner(List.of()).render(script, "", 0);
	}

	private String render(Node parent, String namespace, int depth) {
		StringBuilder sql = new StringBuilder();
		if (depth > MAX_DEPTH) {
			return "";
		}
		NodeList children = parent.getChildNodes();
		for (int i = 0; i < children.getLength(); i++) {
			Node child = children.item(i);
			int cost = child instanceof Element ? 1 : String.valueOf(child.getNodeValue()).length() + 1;
			if (left < 0 || total < 0 || (left -= cost) < 0 || (total -= cost) < 0) {
				break;
			}
			if (child.getNodeType() == Node.TEXT_NODE || child.getNodeType() == Node.CDATA_SECTION_NODE) {
				sql.append(child.getNodeValue());
			}
			else if (child instanceof Element element) {
				sql.append(' ').append(tag(element, namespace, depth + 1)).append(' ');
			}
		}
		return sql.toString();
	}

	private String tag(Element element, String namespace, int depth) {
		return switch (element.getTagName()) {
			case "include" -> {
				String id = element.getAttribute("refid");
				Element fragment = fragments.getOrDefault(id, fragments.get(namespace + "." + id));
				yield fragment == null ? "" : render(fragment, namespace, depth);
			}
			case "where" -> {
				String body = render(element, namespace, depth).strip();
				yield body.isEmpty() ? "" : "WHERE " + body.replaceFirst("(?i)^(AND|OR)\\s", "");
			}
			case "trim" -> trim(element, render(element, namespace, depth).strip());
			case "foreach" -> element.getAttribute("open") + render(element, namespace, depth) + element.getAttribute("close");
			// 첫 갈래만 쓴다
			case "choose" -> elements(element, "when").stream()
				.findFirst()
				.map(when -> render(when, namespace, depth))
				.orElse("");
			case "bind", "selectKey" -> "";
			default -> render(element, namespace, depth);
		};
	}

	private static String trim(Element element, String body) {
		if (body.isEmpty()) {
			return "";
		}
		String prefixes = element.getAttribute("prefixOverrides").strip().replaceAll("(?<!\\s)\\s*+\\|\\s*+", "|");
		String suffixes = element.getAttribute("suffixOverrides").strip().replaceAll("(?<!\\s)\\s*+\\|\\s*+", "|");
		String trimmed = body;
		for (String prefix : prefixes.split("\\|")) {
			if (!prefix.isEmpty() && trimmed.regionMatches(true, 0, prefix, 0, prefix.length())) {
				trimmed = trimmed.substring(prefix.length());
				break;
			}
		}
		for (String suffix : suffixes.split("\\|")) {
			if (!suffix.isEmpty() && trimmed.endsWith(suffix)) {
				trimmed = trimmed.substring(0, trimmed.length() - suffix.length());
				break;
			}
		}
		return element.getAttribute("prefix") + " " + trimmed + " " + element.getAttribute("suffix");
	}

	private static List<Element> elements(Element parent, String tag) {
		List<Element> elements = new ArrayList<>();
		NodeList children = parent.getChildNodes();
		for (int i = 0; i < children.getLength(); i++) {
			if (children.item(i) instanceof Element element && element.getTagName().equals(tag)) {
				elements.add(element);
			}
		}
		return elements;
	}

	/** 올린 파일이므로 외부 DTD나 엔티티는 읽지 않는다. 읽을 수 없는 파일이면 null */
	private static Element parse(String xml) {
		try {
			DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
			factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
			factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
			factory.setExpandEntityReferences(false);
			DocumentBuilder builder = factory.newDocumentBuilder();
			builder.setErrorHandler(new DefaultHandler());
			return builder.parse(new InputSource(new StringReader(DOCTYPE.matcher(xml).replaceFirst("").strip())))
				.getDocumentElement();
		}
		catch (SAXException | IOException e) {
			return null;
		}
		catch (ParserConfigurationException e) {
			throw new IllegalStateException(e);
		}
	}

}
