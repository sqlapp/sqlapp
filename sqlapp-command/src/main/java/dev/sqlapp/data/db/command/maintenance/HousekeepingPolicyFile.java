package dev.sqlapp.data.db.command.maintenance;

import java.util.Iterator;
import java.util.List;

import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPolicy;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPolicy.Keep;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPolicy.RunRecords;
import tools.jackson.databind.JsonNode;

/**
 * Reads the {@code housekeeping} section of {@code maintenance.yaml}.
 */
final class HousekeepingPolicyFile {

	private HousekeepingPolicyFile() {
	}

	record SectionResult(HousekeepingPolicy policy, boolean enabled) {
	}

	static SectionResult read(final JsonNode section, final String place, final List<String> errors) {
		if (section == null || !section.isObject() || section.isEmpty()) {
			errors.add(place + ": must be a mapping with runRecords");
			return null;
		}
		JsonNode runRecordsNode = null;
		boolean enabled = true;
		for (final Iterator<String> names = section.propertyNames().iterator(); names.hasNext();) {
			final String key = names.next();
			if ("runRecords".equals(key)) {
				runRecordsNode = section.get(key);
			} else if ("enabled".equals(key)) {
				final JsonNode value = section.get(key);
				if (value != null && !value.isNull()) {
					if (!value.isBoolean()) {
						errors.add(place + ".enabled: a boolean is required");
					} else {
						enabled = value.asBoolean();
					}
				}
			} else {
				errors.add(place + "." + key + ": unknown key; expected runRecords or enabled");
			}
		}
		if (runRecordsNode == null) {
			errors.add(place + ".runRecords: required");
			return null;
		}
		final RunRecords runRecords = readRunRecords(runRecordsNode, place + ".runRecords", errors);
		return runRecords == null ? null : new SectionResult(new HousekeepingPolicy(runRecords), enabled);
	}

	private static RunRecords readRunRecords(final JsonNode node, final String place, final List<String> errors) {
		if (!node.isObject() || node.isEmpty()) {
			errors.add(place + ": must be a mapping with keep");
			return null;
		}
		JsonNode keepNode = null;
		int keepLatest = HousekeepingPolicy.DEFAULT_KEEP_LATEST;
		boolean valid = true;
		for (final Iterator<String> names = node.propertyNames().iterator(); names.hasNext();) {
			final String key = names.next();
			final JsonNode value = node.get(key);
			switch (key) {
			case "keep" -> keepNode = value;
			case "keepLatest" -> {
				if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < 0) {
					errors.add(place + ".keepLatest: must be an integer of 0 or more");
					valid = false;
				} else {
					keepLatest = value.asInt();
				}
			}
			default -> {
				errors.add(place + "." + key + ": unknown key; use keep or keepLatest");
				valid = false;
			}
			}
		}
		if (keepNode == null) {
			errors.add(place + ".keep: required");
			return null;
		}
		final Keep keep = readKeep(keepNode, place + ".keep", errors);
		if (!valid || keep == null) {
			return null;
		}
		return new RunRecords(keep, keepLatest);
	}

	private static Keep readKeep(final JsonNode node, final String place, final List<String> errors) {
		if (!node.isObject() || node.size() != 1) {
			errors.add(place + ": must be a mapping with exactly one of days or months");
			return null;
		}
		final String key = node.propertyNames().iterator().next();
		final JsonNode value = node.get(key);
		final Keep.Unit unit;
		if ("days".equals(key)) {
			unit = Keep.Unit.DAYS;
		} else if ("months".equals(key)) {
			unit = Keep.Unit.MONTHS;
		} else {
			errors.add(place + "." + key + ": unknown key; use days or months");
			return null;
		}
		if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < 1) {
			errors.add(place + "." + key + ": must be an integer of 1 or more");
			return null;
		}
		return new Keep(value.asInt(), unit);
	}
}
