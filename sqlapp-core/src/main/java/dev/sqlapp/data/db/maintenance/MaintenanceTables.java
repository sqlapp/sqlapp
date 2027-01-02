package dev.sqlapp.data.db.maintenance;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;

/**
 * Resolves the {@code tables} and {@code excludeTables} of maintenance policies
 * that cover many tables, such as those of indexes and statistics.
 */
public final class MaintenanceTables {

	private MaintenanceTables() {
	}

	/**
	 * The tables a policy names.
	 *
	 * @param policyId      the policy
	 * @param tables        {@code table} or {@code schema.table}; empty for every
	 *                      table
	 * @param excludeTables names to leave out, with {@code *} as a wildcard
	 */
	public record Target(String policyId, List<String> tables, List<String> excludeTables) {
	}

	/** What is wrong with the tables of a policy. */
	public enum Code {
		TABLE_NOT_FOUND, AMBIGUOUS_TABLE, EXCLUDE_MATCHES_NOTHING, DUPLICATE_POLICY_ID, DUPLICATE_POLICY_TABLE;

		/** @return {@code true} when the policy can still run */
		public boolean isWarning() {
			return this == EXCLUDE_MATCHES_NOTHING;
		}
	}

	/** One problem, naming the table. */
	public record Problem(Code code, String message) {
	}

	/**
	 * The tables each policy covers. A table belongs to one policy of a kind only.
	 *
	 * @param kind     kind of the policies, for messages, such as {@code index}
	 * @param targets  policies in file order
	 * @param tables   every user table of the database
	 * @param problems receives each policy ID once with {@code null}, then each of
	 *                 its problems
	 * @return the tables of each policy by ID, in name order
	 */
	public static Map<String, List<TableIdentity>> select(String kind, List<Target> targets,
			List<TableIdentity> tables, BiConsumer<String, Problem> problems) {
		Map<String, List<TableIdentity>> result = new LinkedHashMap<>();
		Map<Long, String> owners = new HashMap<>();
		for (Target target : targets) {
			String id = target.policyId();
			problems.accept(id, null);
			if (result.containsKey(id)) {
				problems.accept(id, new Problem(Code.DUPLICATE_POLICY_ID, "duplicate policy id " + id));
				continue;
			}
			List<TableIdentity> selected = new ArrayList<>();
			if (target.tables().isEmpty()) {
				selected.addAll(tables);
			} else {
				for (String name : target.tables()) {
					TableIdentity table = resolve(id, name, tables, problems);
					if (table != null && selected.stream().noneMatch(t -> t.id() == table.id())) {
						selected.add(table);
					}
				}
			}
			for (String pattern : target.excludeTables()) {
				Pattern regex = glob(pattern);
				boolean matched = false;
				for (TableIdentity table : tables) {
					if (regex.matcher(table.schemaName() + "." + table.tableName()).matches()
							|| !pattern.contains(".") && regex.matcher(table.tableName()).matches()) {
						matched = true;
						selected.removeIf(t -> t.id() == table.id());
					}
				}
				if (!matched) {
					problems.accept(id, new Problem(Code.EXCLUDE_MATCHES_NOTHING,
							"excludeTables " + pattern + " matches no table"));
				}
			}
			selected.sort(Comparator.comparing(TableIdentity::schemaName).thenComparing(TableIdentity::tableName));
			for (TableIdentity table : selected) {
				String owner = owners.putIfAbsent(table.id(), id);
				if (owner != null) {
					problems.accept(id, new Problem(Code.DUPLICATE_POLICY_TABLE, table.schemaName() + "."
							+ table.tableName() + " is covered by the " + kind + " policy " + owner + " too"));
				}
			}
			result.put(id, List.copyOf(selected));
		}
		return result;
	}

	private static TableIdentity resolve(String id, String name, List<TableIdentity> tables,
			BiConsumer<String, Problem> problems) {
		int dot = name.indexOf('.');
		String schema = dot < 0 ? null : name.substring(0, dot);
		String table = dot < 0 ? name : name.substring(dot + 1);
		List<TableIdentity> found = tables.stream()
				.filter(t -> t.tableName().equals(table) && (schema == null || t.schemaName().equals(schema))).toList();
		if (found.isEmpty()) {
			found = tables.stream().filter(t -> t.tableName().equalsIgnoreCase(table)
					&& (schema == null || t.schemaName().equalsIgnoreCase(schema))).toList();
		}
		if (found.isEmpty()) {
			problems.accept(id, new Problem(Code.TABLE_NOT_FOUND, "table " + name + " is not found"));
			return null;
		}
		if (found.size() > 1) {
			problems.accept(id, new Problem(Code.AMBIGUOUS_TABLE, "table " + name + " is in the schemas "
					+ found.stream().map(TableIdentity::schemaName).toList() + "; name the schema"));
			return null;
		}
		return found.getFirst();
	}

	private static Pattern glob(String pattern) {
		StringBuilder regex = new StringBuilder();
		for (String part : pattern.split("\\*", -1)) {
			if (!regex.isEmpty()) {
				regex.append(".*");
			}
			regex.append(Pattern.quote(part));
		}
		return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE);
	}
}
