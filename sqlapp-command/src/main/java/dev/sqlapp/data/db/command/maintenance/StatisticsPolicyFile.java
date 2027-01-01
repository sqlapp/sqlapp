package dev.sqlapp.data.db.command.maintenance;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicy;
import tools.jackson.databind.JsonNode;

/**
 * Reads the {@code statistics} section of a maintenance policy file:
 *
 * <pre>
 * statistics:
 *   - id: all-statistics
 *     excludeTables: [dbo.staging_*]
 *     minModifications: 1000
 *     modificationRatio: 0.10
 *     maxAge: P7D
 *     sample: DEFAULT
 *     statementTimeout: PT1H
 * </pre>
 *
 * Only {@code id} is required. Unknown keys are errors; every error names its
 * place, such as {@code statistics[0].maxAge}.
 */
public final class StatisticsPolicyFile {

	private static final Set<String> KEYS = Set.of("id", "enabled", "tables", "excludeTables", "minModifications",
			"modificationRatio", "maxAge", "sample", "statementTimeout");

	private StatisticsPolicyFile() {
	}

	/**
	 * Reads the policies of a {@code statistics} section in file order. Each error
	 * is added to {@code errors}; a policy with an error is left out.
	 */
	static MaintenancePolicyFile.Section<StatisticsPolicy> read(JsonNode list, String path, List<String> errors) {
		if (list == null || !list.isArray() || list.isEmpty()) {
			errors.add(path + ": a non-empty list is required");
			return MaintenancePolicyFile.Section.empty();
		}
		List<StatisticsPolicy> enabled = new ArrayList<>();
		List<String> allIds = new ArrayList<>();
		List<String> disabledIds = new ArrayList<>();
		Set<String> ids = new HashSet<>();
		for (int i = 0; i < list.size(); i++) {
			String itemPath = path + "[" + i + "]";
			JsonNode node = list.get(i);
			try {
				StatisticsPolicy policy = policy(node, itemPath);
				boolean isEnabled = IndexPolicyFile.bool(node, "enabled", itemPath, true);
				if (!ids.add(policy.id())) {
					throw new CommandException(itemPath + ".id: duplicate policy id: " + policy.id());
				}
				allIds.add(policy.id());
				if (isEnabled) {
					enabled.add(policy);
				} else {
					disabledIds.add(policy.id());
				}
			} catch (CommandException e) {
				errors.add(e.getMessage());
			}
		}
		return new MaintenancePolicyFile.Section<>(List.copyOf(enabled), List.copyOf(allIds), List.copyOf(disabledIds));
	}

	private static StatisticsPolicy policy(JsonNode node, String path) {
		IndexPolicyFile.mapping(node, path);
		IndexPolicyFile.keys(node, KEYS, path);
		String id = IndexPolicyFile.text(node, "id", path, true);
		List<String> tables = IndexPolicyFile.names(node, "tables", path);
		List<String> excludeTables = IndexPolicyFile.names(node, "excludeTables", path);
		long minModifications = IndexPolicyFile.integer(node, "minModifications", path, 1, Long.MAX_VALUE,
				StatisticsPolicy.DEFAULT_MIN_MODIFICATIONS);
		JsonNode ratio = node.get("modificationRatio");
		if (ratio != null && !ratio.isNumber()) {
			throw new CommandException(path + ".modificationRatio: must be from 0 to 1, such as 0.10 for 10%");
		}
		Duration maxAge = IndexPolicyFile.duration(node, "maxAge", path);
		StatisticsPolicy.Sample sample = sample(node.get("sample"), path);
		Duration statementTimeout = IndexPolicyFile.duration(node, "statementTimeout", path);
		try {
			return new StatisticsPolicy(id, tables, excludeTables, minModifications,
					ratio == null ? StatisticsPolicy.DEFAULT_MODIFICATION_RATIO : ratio.asDouble(), maxAge, sample,
					statementTimeout);
		} catch (IllegalArgumentException e) {
			throw new CommandException(path + "." + e.getMessage(), e);
		}
	}

	private static StatisticsPolicy.Sample sample(JsonNode node, String path) {
		if (node == null) {
			return StatisticsPolicy.Sample.DEFAULT;
		}
		if (node.isIntegralNumber() && node.canConvertToInt() && node.asInt() >= 1 && node.asInt() <= 100) {
			return StatisticsPolicy.Sample.percent(node.asInt());
		}
		return switch (node.isString() ? node.asString().toUpperCase(Locale.ROOT) : "") {
		case "DEFAULT" -> StatisticsPolicy.Sample.DEFAULT;
		case "FULLSCAN" -> StatisticsPolicy.Sample.FULLSCAN;
		case "RESAMPLE" -> StatisticsPolicy.Sample.RESAMPLE;
		default -> throw new CommandException(
				path + ".sample: use DEFAULT, FULLSCAN, RESAMPLE or a whole percentage from 1 to 100");
		};
	}
}
