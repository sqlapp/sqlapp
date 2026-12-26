package dev.sqlapp.data.db.command.maintenance;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicy;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPolicy;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;
import dev.sqlapp.data.db.maintenance.MaintenanceKind;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;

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
 * {@link IndexPolicyFile}. Policy IDs are unique across the whole file. The
 * sections {@code statistics} and {@code housekeeping} are
 * specified but not supported by this version; a file with one of them is an
 * error, so that a policy is never ignored without notice. Unknown and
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

	/**
	 * The policies of a maintenance policy file.
	 *
	 * @param kinds        the kinds that have a section in the file
	 * @param partitions   policies of the {@code partitions} section, in file order;
	 *                     empty without that section
	 * @param rowPurge     policies of the {@code rowPurge} section, in file order;
	 *                     empty without that section
	 * @param indexes      policies of the {@code indexes} section, in file order;
	 *                     empty without that section
	 * @param housekeeping policy of the {@code housekeeping} section, or
	 *                     {@code null} without that section
	 */
	public record Policies(Set<MaintenanceKind> kinds, List<PartitionPolicy> partitions,
			List<RowPurgePolicy> rowPurge, List<IndexPolicy> indexes, HousekeepingPolicy housekeeping) {

		public Policies {
			kinds = kinds.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(kinds));
			partitions = List.copyOf(partitions);
			rowPurge = List.copyOf(rowPurge);
			indexes = List.copyOf(indexes);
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
		Set<MaintenanceKind> kinds = EnumSet.noneOf(MaintenanceKind.class);
		List<PartitionPolicy> partitions = new ArrayList<>();
		List<RowPurgePolicy> rowPurge = new ArrayList<>();
		List<IndexPolicy> indexes = new ArrayList<>();
		HousekeepingPolicy housekeeping = null;
		if (root == null || root.isMissingNode() || root.isNull() || !root.isObject() || root.isEmpty()) {
			errors.add("the file must have at least one of the sections " + sectionNames());
		} else {
			for (Iterator<String> names = root.propertyNames().iterator(); names.hasNext();) {
				String name = names.next();
				if ("formatVersion".equals(name)) {
					validateFormatVersion(root.get(name), errors);
					continue;
				}
				MaintenanceKind kind = kind(name);
				if (kind == null) {
					errors.add(name + ": unknown section; use one of " + sectionNames());
					continue;
				}
				kinds.add(kind);
				if (!kind.isImplemented()) {
					errors.add(name + ": this kind of maintenance is not supported by this version of sqlapp yet");
				} else if (kind == MaintenanceKind.PARTITIONS) {
					partitions.addAll(PartitionPolicyFile.read(root.get(name), name, errors));
				} else if (kind == MaintenanceKind.ROW_PURGE) {
					rowPurge.addAll(RowPurgePolicyFile.read(root.get(name), name, errors));
				} else if (kind == MaintenanceKind.INDEXES) {
					indexes.addAll(IndexPolicyFile.read(root.get(name), name, errors));
				} else if (kind == MaintenanceKind.HOUSEKEEPING) {
					housekeeping = HousekeepingPolicyFile.read(root.get(name), name, errors);
				}
			}
			if (kinds.isEmpty() && errors.isEmpty()) {
				errors.add("the file must have at least one of the sections " + sectionNames());
			}
			java.util.Map<String, String> owners = new java.util.HashMap<>();
			partitions.forEach(p -> owners.putIfAbsent(p.id(), MaintenanceKind.PARTITIONS.sectionName()));
			unique(owners, MaintenanceKind.ROW_PURGE, rowPurge.stream().map(RowPurgePolicy::id).toList(), errors);
			unique(owners, MaintenanceKind.INDEXES, indexes.stream().map(IndexPolicy::id).toList(), errors);
		}
		if (!errors.isEmpty()) {
			throw new CommandException("Maintenance policy file has errors: " + source + System.lineSeparator()
					+ "  " + String.join(System.lineSeparator() + "  ", errors));
		}
		return new Policies(kinds, partitions, rowPurge, indexes, housekeeping);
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
