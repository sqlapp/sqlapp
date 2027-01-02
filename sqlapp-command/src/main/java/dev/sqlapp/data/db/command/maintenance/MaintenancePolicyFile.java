package dev.sqlapp.data.db.command.maintenance;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicy;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPolicy;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;
import dev.sqlapp.data.db.maintenance.MaintenanceKind;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicy;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Reads a maintenance policy file ({@code maintenance.yaml}). The root has one
 * section for each kind of maintenance:
 *
 * <pre>
 * partitions:
 *   - id: events-monthly
 *     table: public.events
 *     interval: MONTH
 *     timeZone: Asia/Tokyo
 *     ahead: 3
 *     retention:
 *       months: 12
 * </pre>
 *
 * At least one section is required. The items of {@code partitions} are read by
 * {@link PartitionPolicyFile}, those of {@code rowPurge} by
 * {@link RowPurgePolicyFile}, those of {@code indexes} by
 * {@link IndexPolicyFile}, those of {@code statistics} by
 * {@link StatisticsPolicyFile} and the {@code housekeeping} mapping by
 * {@link HousekeepingPolicyFile}. Policy IDs are unique across the whole file. Unknown and
 * duplicate keys are errors, and every error is reported with its place, such
 * as {@code partitions[1].retention}.
 */
public final class MaintenancePolicyFile {

	public static final int FORMAT_VERSION = 1;

	private static final YAMLMapper MAPPER = YAMLMapper.builder()
			.enable(tools.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
			.enable(tools.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

	private MaintenancePolicyFile() {
	}

	record Section<T>(List<T> enabled, List<String> allIds, List<String> disabledIds) {
		static <T> Section<T> empty() {
			return new Section<>(List.of(), List.of(), List.of());
		}
	}

	/**
	 * The policies of a maintenance policy file.
	 *
	 * @param enabled          whether the whole policy file is enabled
	 * @param kinds            the kinds that have a section in the file
	 * @param partitions       enabled policies of the {@code partitions} section,
	 *                         in file order; empty without that section or when
	 *                         disabled
	 * @param rowPurge         enabled policies of the {@code rowPurge} section, in
	 *                         file order; empty without that section or when
	 *                         disabled
	 * @param indexes          enabled policies of the {@code indexes} section, in
	 *                         file order; empty without that section or when
	 *                         disabled
	 * @param statistics       enabled policies of the {@code statistics} section,
	 *                         in file order; empty without that section or when
	 *                         disabled
	 * @param housekeeping     enabled policy of the {@code housekeeping} section,
	 *                         or {@code null} without that section or when disabled
	 * @param disabledPolicies disabled policy IDs per kind (or
	 *                         {@code ["housekeeping"]} for a disabled housekeeping
	 *                         section)
	 */
	public record Policies(boolean enabled, Set<MaintenanceKind> kinds, List<PartitionPolicy> partitions,
			List<RowPurgePolicy> rowPurge, List<IndexPolicy> indexes, List<StatisticsPolicy> statistics,
			HousekeepingPolicy housekeeping, Map<MaintenanceKind, List<String>> disabledPolicies) {

		public Policies {
			kinds = kinds.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(kinds));
			partitions = List.copyOf(partitions);
			rowPurge = List.copyOf(rowPurge);
			indexes = List.copyOf(indexes);
			statistics = List.copyOf(statistics);
			Map<MaintenanceKind, List<String>> copied = new EnumMap<>(MaintenanceKind.class);
			if (disabledPolicies != null) {
				disabledPolicies.forEach((k, v) -> {
					if (v != null && !v.isEmpty()) {
						copied.put(k, List.copyOf(v));
					}
				});
			}
			disabledPolicies = java.util.Collections.unmodifiableMap(copied);
		}

		/** @return disabled policy IDs for the given kind, or empty */
		public List<String> disabledPolicies(MaintenanceKind kind) {
			return disabledPolicies.getOrDefault(kind, List.of());
		}

		/** @return {@code true} when any policy or section is disabled */
		public boolean hasDisabledPolicies() {
			return !disabledPolicies.isEmpty();
		}
	}

	/**
	 * @param file YAML file, in UTF-8
	 * @return the policies
	 * @throws CommandException when the file cannot be read or has errors
	 */
	public static Policies read(File file) {
		try (InputStream input = Files.newInputStream(file.toPath());
				Reader reader = new java.io.InputStreamReader(input, StandardCharsets.UTF_8)) {
			return read(reader, file.getPath());
		} catch (IOException e) {
			throw new CommandException("Maintenance policy file cannot be read: " + file + ": " + e.getMessage(), e);
		}
	}

	/**
	 * @param yaml YAML text
	 * @return the policies
	 * @throws CommandException when the text has errors
	 */
	public static Policies read(String yaml) {
		return read(new StringReader(yaml), "policy text");
	}

	private static Policies read(Reader reader, String source) {
		JsonNode root;
		try {
			root = MAPPER.readTree(reader);
		} catch (JacksonException e) {
			throw new CommandException(
					"Maintenance policy file is not valid YAML: " + source + ": " + e.getOriginalMessage(), e);
		}
		List<String> errors = new ArrayList<>();
		boolean enabled = true;
		Set<MaintenanceKind> kinds = EnumSet.noneOf(MaintenanceKind.class);
		Section<PartitionPolicy> partitions = Section.empty();
		Section<RowPurgePolicy> rowPurge = Section.empty();
		Section<IndexPolicy> indexes = Section.empty();
		Section<StatisticsPolicy> statistics = Section.empty();
		HousekeepingPolicyFile.SectionResult housekeeping = null;
		if (root == null || root.isMissingNode() || root.isNull() || !root.isObject() || root.isEmpty()) {
			errors.add("the file must have at least one of the sections " + sectionNames());
		} else {
			for (Iterator<String> names = root.propertyNames().iterator(); names.hasNext();) {
				String name = names.next();
				if ("formatVersion".equals(name)) {
					validateFormatVersion(root.get(name), errors);
					continue;
				}
				if ("enabled".equals(name)) {
					enabled = readEnabled(root.get(name), errors);
					continue;
				}
				MaintenanceKind kind = kind(name);
				if (kind == null) {
					errors.add(name + ": unknown section; use one of " + sectionNames());
					continue;
				}
				kinds.add(kind);
				if (kind == MaintenanceKind.PARTITIONS) {
					partitions = PartitionPolicyFile.read(root.get(name), name, errors);
				} else if (kind == MaintenanceKind.ROW_PURGE) {
					rowPurge = RowPurgePolicyFile.read(root.get(name), name, errors);
				} else if (kind == MaintenanceKind.INDEXES) {
					indexes = IndexPolicyFile.read(root.get(name), name, errors);
				} else if (kind == MaintenanceKind.STATISTICS) {
					statistics = StatisticsPolicyFile.read(root.get(name), name, errors);
				} else if (kind == MaintenanceKind.HOUSEKEEPING) {
					housekeeping = HousekeepingPolicyFile.read(root.get(name), name, errors);
				}
			}
			if (kinds.isEmpty() && errors.isEmpty()) {
				errors.add("the file must have at least one of the sections " + sectionNames());
			}
			java.util.Map<String, String> owners = new java.util.HashMap<>();
			partitions.allIds().forEach(id -> owners.putIfAbsent(id, MaintenanceKind.PARTITIONS.sectionName()));
			unique(owners, MaintenanceKind.ROW_PURGE, rowPurge.allIds(), errors);
			unique(owners, MaintenanceKind.INDEXES, indexes.allIds(), errors);
			unique(owners, MaintenanceKind.STATISTICS, statistics.allIds(), errors);
		}
		if (!errors.isEmpty()) {
			throw new CommandException("Maintenance policy file has errors: " + source + System.lineSeparator()
					+ "  " + String.join(System.lineSeparator() + "  ", errors));
		}
		Map<MaintenanceKind, List<String>> disabled = new EnumMap<>(MaintenanceKind.class);
		if (!enabled) {
			if (!partitions.allIds().isEmpty()) {
				disabled.put(MaintenanceKind.PARTITIONS, partitions.allIds());
			}
			if (!rowPurge.allIds().isEmpty()) {
				disabled.put(MaintenanceKind.ROW_PURGE, rowPurge.allIds());
			}
			if (!indexes.allIds().isEmpty()) {
				disabled.put(MaintenanceKind.INDEXES, indexes.allIds());
			}
			if (!statistics.allIds().isEmpty()) {
				disabled.put(MaintenanceKind.STATISTICS, statistics.allIds());
			}
			if (housekeeping != null) {
				disabled.put(MaintenanceKind.HOUSEKEEPING, List.of(MaintenanceKind.HOUSEKEEPING.sectionName()));
			}
			return new Policies(false, kinds, List.of(), List.of(), List.of(), List.of(), null, disabled);
		}
		if (!partitions.disabledIds().isEmpty()) {
			disabled.put(MaintenanceKind.PARTITIONS, partitions.disabledIds());
		}
		if (!rowPurge.disabledIds().isEmpty()) {
			disabled.put(MaintenanceKind.ROW_PURGE, rowPurge.disabledIds());
		}
		if (!indexes.disabledIds().isEmpty()) {
			disabled.put(MaintenanceKind.INDEXES, indexes.disabledIds());
		}
		if (!statistics.disabledIds().isEmpty()) {
			disabled.put(MaintenanceKind.STATISTICS, statistics.disabledIds());
		}
		HousekeepingPolicy enabledHousekeeping = null;
		if (housekeeping != null) {
			if (housekeeping.enabled()) {
				enabledHousekeeping = housekeeping.policy();
			} else {
				disabled.put(MaintenanceKind.HOUSEKEEPING, List.of(MaintenanceKind.HOUSEKEEPING.sectionName()));
			}
		}
		return new Policies(true, kinds, partitions.enabled(), rowPurge.enabled(), indexes.enabled(),
				statistics.enabled(), enabledHousekeeping, disabled);
	}

	private static boolean readEnabled(JsonNode node, List<String> errors) {
		if (node == null || node.isNull()) {
			return true;
		}
		if (!node.isBoolean()) {
			errors.add("enabled: a boolean is required: " + node);
			return true;
		}
		return node.asBoolean();
	}

	private static void validateFormatVersion(JsonNode node, List<String> errors) {
		if (node == null || node.isNull()) {
			return;
		}
		if (!node.isIntegralNumber() || !node.canConvertToInt()) {
			errors.add("formatVersion: an integer is required: " + node);
			return;
		}
		if (node.asInt() != FORMAT_VERSION) {
			errors.add("formatVersion: unsupported version " + node.asInt() + " (expected " + FORMAT_VERSION + ")");
		}
	}

	private static void unique(java.util.Map<String, String> owners, MaintenanceKind kind, List<String> ids,
			List<String> errors) {
		for (String id : ids) {
			String owner = owners.putIfAbsent(id, kind.sectionName());
			if (owner != null) {
				errors.add(kind.sectionName() + ": policy id " + id + " is used in " + owner
						+ " too; IDs are unique across the file");
			}
		}
	}

	private static MaintenanceKind kind(String sectionName) {
		for (MaintenanceKind kind : MaintenanceKind.values()) {
			if (kind.sectionName().equals(sectionName)) {
				return kind;
			}
		}
		return null;
	}

	private static String sectionNames() {
		List<String> names = new ArrayList<>();
		for (MaintenanceKind kind : MaintenanceKind.values()) {
			names.add(kind.sectionName());
		}
		return String.join(", ", names);
	}
}
