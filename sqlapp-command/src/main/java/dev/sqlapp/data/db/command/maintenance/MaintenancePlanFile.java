package dev.sqlapp.data.db.command.maintenance;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.maintenance.MaintenanceKind;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The JSON plan written by {@link PlanMaintenanceCommand}: one section for each
 * kind of maintenance planned, under {@code kinds}, such as
 * {@code kinds.partitions}. Each section keeps its own format and fingerprints,
 * so that an approval can cover some kinds and not others.
 */
public final class MaintenancePlanFile {

	/** Format version of the plan file. */
	public static final int FORMAT_VERSION = 1;

	private static final JsonMapper MAPPER = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

	private MaintenancePlanFile() {
	}

	/**
	 * @param sections the section of each kind planned, as maps, lists and strings
	 * @return the plan as JSON
	 */
	public static String toJson(Map<MaintenanceKind, Map<String, Object>> sections) {
		Map<String, Object> root = new LinkedHashMap<>();
		root.put("formatVersion", FORMAT_VERSION);
		Map<String, Object> kinds = new LinkedHashMap<>();
		for (MaintenanceKind kind : MaintenanceKind.values()) {
			if (sections.containsKey(kind)) {
				kinds.put(kind.sectionName(), sections.get(kind));
			}
		}
		root.put("kinds", kinds);
		return MAPPER.writeValueAsString(root);
	}

	/**
	 * @param file plan file
	 * @return the root of the plan
	 * @throws CommandException when the file cannot be read or is not a plan of
	 *                          this format version
	 */
	public static JsonNode read(File file) {
		String json;
		try {
			json = Files.readString(file.toPath(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new CommandException("Approved plan cannot be read: " + file + ": " + e.getMessage(), e);
		}
		return read(json);
	}

	/**
	 * @param json plan text
	 * @return the root of the plan
	 * @throws CommandException when the text is not a plan of this format version
	 */
	public static JsonNode read(String json) {
		JsonNode root;
		try {
			root = MAPPER.readTree(json);
		} catch (JacksonException e) {
			throw new CommandException("Approved plan is not valid JSON: " + e.getOriginalMessage(), e);
		}
		if (root == null || !root.isObject() || root.path("formatVersion").asInt(-1) != FORMAT_VERSION
				|| !root.path("kinds").isObject()) {
			throw new CommandException("Not a maintenance plan of format version " + FORMAT_VERSION
					+ "; make the plan again with planMaintenance");
		}
		return root;
	}

	/**
	 * @param root root of a plan
	 * @param kind kind of maintenance
	 * @return the section of the kind, or {@code null} when the plan has none
	 */
	public static JsonNode section(JsonNode root, MaintenanceKind kind) {
		JsonNode section = root.path("kinds").get(kind.sectionName());
		return section == null || section.isNull() ? null : section;
	}
}
