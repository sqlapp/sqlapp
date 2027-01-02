package dev.sqlapp.maven;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.TreeMap;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

/** The descriptor is written by hand, so check it against the goals. */
class PluginDescriptorTest {

	@Test
	void parametersMatchTheFieldsOfTheGoals() throws Exception {
		final List<String> goals = new ArrayList<>();
		for (final Element mojo : children(child(descriptor().getDocumentElement(), "mojos"))) {
			goals.add(text(mojo, "goal"));
			final Class<?> type = Class.forName(text(mojo, "implementation"));
			type.getConstructor().newInstance();
			final var fields = new TreeMap<String, String>();
			for (Class<?> c = type; c != null; c = c.getSuperclass()) {
				for (final var field : c.getDeclaredFields()) {
					if (field.isAnnotationPresent(GoalParameter.class)) {
						fields.put(field.getName(), field.getType().getName());
					}
				}
			}
			final var parameters = new TreeMap<String, String>();
			for (final Element parameter : children(child(mojo, "parameters"))) {
				parameters.put(text(parameter, "name"), text(parameter, "type"));
				assertFalse(text(parameter, "description").isBlank());
			}
			assertEquals(fields, parameters);
			final var configuration = new TreeMap<String, String>();
			final var properties = new HashSet<String>();
			for (final Element value : children(child(mojo, "configuration"))) {
				configuration.put(value.getTagName(), value.getAttribute("implementation"));
				if (value.getTagName().equals("project")) {
					assertEquals("${project}", value.getAttribute("default-value"));
					continue;
				}
				assertTrue(value.getTextContent().matches("\\$\\{sqlapp\\.\\w+}"), value.getTextContent());
				assertTrue(properties.add(value.getTextContent()), value.getTextContent());
			}
			assertEquals(fields, configuration);
		}
		assertEquals(List.of("exportSchemaXml", "generateHtmlDocs", "generateJavaEntities"), goals);
	}

	@Test
	void versionIsFilledInByTheBuild() throws Exception {
		assertTrue(text(descriptor().getDocumentElement(), "version").matches("\\d+\\..+"));
	}

	private static Document descriptor() throws Exception {
		try (var input = AbstractSqlappMojo.class.getResourceAsStream("/META-INF/maven/plugin.xml")) {
			return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(input);
		}
	}

	private static List<Element> children(final Element parent) {
		final var result = new ArrayList<Element>();
		for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
			if (node instanceof Element element) {
				result.add(element);
			}
		}
		return result;
	}

	private static Element child(final Element parent, final String name) {
		return children(parent).stream().filter(e -> e.getTagName().equals(name)).findFirst().orElseThrow();
	}

	private static String text(final Element parent, final String name) {
		return child(parent, name).getTextContent();
	}
}
