/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.partition;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseDdlParser;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

/**
 * Validates ClickHouse {@code MOVE PARTITION TO TABLE} target-table
 * compatibility across ClickHouse 24.8 and 25.8.
 */
public final class ClickHouseMoveCompatibility {

	private static final Pattern ENGINE_CLAUSE_END = Pattern.compile(
			"\\b(?:PARTITION\\s+BY|ORDER\\s+BY|PRIMARY\\s+KEY|SAMPLE\\s+BY|TTL|SETTINGS)\\b", Pattern.CASE_INSENSITIVE);
	private static final Pattern TABLE_TTL_START = Pattern.compile("\\bTTL\\b", Pattern.CASE_INSENSITIVE);
	private static final Pattern ALLOWED_TTL_ACTION = Pattern.compile("\\b(?:TO\\s+DISK|TO\\s+VOLUME|RECOMPRESS)\\b",
			Pattern.CASE_INSENSITIVE);
	private static final Pattern DISALLOWED_TTL_ACTION = Pattern.compile("\\b(?:DELETE|GROUP\\s+BY)\\b",
			Pattern.CASE_INSENSITIVE);

	private ClickHouseMoveCompatibility() {
	}

	/**
	 * Resolves the target table of a {@code MOVE} policy from {@code tables}.
	 */
	public static Table resolveTarget(Table source, PartitionPolicy policy, Collection<Table> tables) {
		if (policy.expiry() == null || policy.expiry().targetTable() == null || tables == null) {
			return null;
		}
		String[] parts = splitTargetTable(source.getSchemaName(), policy.expiry().targetTable());
		String targetDb = parts[0];
		String targetName = parts[1];
		for (Table t : tables) {
			if (Objects.equals(t.getSchemaName(), targetDb) && Objects.equals(t.getName(), targetName)) {
				return t;
			}
		}
		return null;
	}

	/**
	 * Splits {@code schema.table} or unqualified {@code table} using
	 * {@code defaultSchema}.
	 */
	public static String[] splitTargetTable(String defaultSchema, String targetTable) {
		return dev.sqlapp.data.db.maintenance.partition.PartitionExpiry.splitTargetTable(defaultSchema, targetTable);
	}

	/**
	 * Validates every mandatory ClickHouse {@code MOVE PARTITION TO TABLE}
	 * requirement. Returns an empty list when compatible.
	 */
	public static List<String> checkCompatibility(Table source, Table target) {
		List<String> problems = new ArrayList<>();
		if (target == null) {
			problems.add("MOVE target table does not exist");
			return problems;
		}
		if (Objects.equals(source.getSchemaName(), target.getSchemaName())
				&& Objects.equals(source.getName(), target.getName())) {
			problems.add("MOVE target table must differ from the source table");
			return problems;
		}
		String targetUuid = target.getSpecifics().get(ClickHousePartitionInspector.TABLE_UUID_KEY);
		if (targetUuid == null || targetUuid.isBlank() || ClickHousePartitionInspector.ZERO_UUID.equals(targetUuid)) {
			problems.add("MOVE target table " + target.getName()
					+ " has no valid non-zero UUID (Ordinary database or missing metadata)");
		}
		String sourceUuid = source.getSpecifics().get(ClickHousePartitionInspector.TABLE_UUID_KEY);
		if (sourceUuid != null && sourceUuid.equals(targetUuid)) {
			problems.add("MOVE target table has the same UUID as the source table");
		}

		// Engine family + arguments exact match
		String targetEngine = target.getSpecifics().get("clickhouse.engine");
		if (targetEngine == null || targetEngine.isBlank() || targetEngine.startsWith("Replicated")
				|| targetEngine.startsWith("Shared") || !targetEngine.endsWith("MergeTree")) {
			problems.add("MOVE target table engine must be a non-replicated MergeTree engine, not " + targetEngine);
		}
		String srcEngineSpec = extractEngineWithArgs(source);
		String dstEngineSpec = extractEngineWithArgs(target);
		if (!Objects.equals(srcEngineSpec, dstEngineSpec)) {
			problems.add(
					"MOVE target engine differs from source: source=" + srcEngineSpec + ", target=" + dstEngineSpec);
		}

		// Columns: exact names, physical types, and order
		List<String> srcCols = columnSignatures(source);
		List<String> dstCols = columnSignatures(target);
		if (!srcCols.equals(dstCols)) {
			problems.add("MOVE target columns differ from source: source=" + srcCols + ", target=" + dstCols);
		}

		// Keys and storage policy
		for (String[] field : new String[][] { { "clickhouse.partition_key", "PARTITION BY" },
				{ "clickhouse.sorting_key", "ORDER BY" }, { "clickhouse.primary_key", "PRIMARY KEY" },
				{ "clickhouse.storage_policy", "storage_policy" } }) {
			String sVal = normalizeKey(source.getSpecifics().get(field[0]));
			String dVal = normalizeKey(target.getSpecifics().get(field[0]));
			if (!Objects.equals(sVal, dVal)) {
				problems.add("MOVE target " + field[1] + " differs from source: source=" + sVal + ", target=" + dVal);
			}
		}

		// Skipping indices: exact match (ClickHouse 24.8 rejects extra indices on
		// target)
		Set<String> srcIndices = indexSignatures(source);
		Set<String> dstIndices = indexSignatures(target);
		if (!srcIndices.equals(dstIndices)) {
			problems.add("MOVE target skipping indices must match source exactly: source=" + srcIndices + ", target="
					+ dstIndices);
		}

		// Projections: exact match (ClickHouse 24.8 rejects extra projections on
		// target)
		Set<String> srcProjections = projectionSignatures(source);
		Set<String> dstProjections = projectionSignatures(target);
		if (!srcProjections.equals(dstProjections)) {
			problems.add("MOVE target projections must match source exactly: source=" + srcProjections + ", target="
					+ dstProjections);
		}

		// Target column-level TTL check (clears column values on merge)
		if (hasColumnTtl(target)) {
			problems.add("MOVE target table " + target.getName()
					+ " has a column-level TTL that would clear moved column values on merge");
		}

		// Target table-level TTL check (only TO DISK / TO VOLUME / RECOMPRESS are
		// allowed)
		if (hasDisallowedTableTtl(target)) {
			problems.add("MOVE target table " + target.getName()
					+ " has a row-deleting or GROUP BY TTL that would delete or aggregate moved rows on merge");
		}
		return problems;
	}

	/**
	 * Produces a deterministic structural + identity fingerprint of {@code target}
	 * for {@code stateFingerprint}.
	 */
	public static String targetFingerprint(Table target) {
		if (target == null) {
			return null;
		}
		return String.join("|", String.valueOf(target.getSchemaName()), String.valueOf(target.getName()),
				String.valueOf(target.getSpecifics().get(ClickHousePartitionInspector.TABLE_UUID_KEY)),
				String.valueOf(extractEngineWithArgs(target)), String.valueOf(columnSignatures(target)),
				normalizeKey(target.getSpecifics().get("clickhouse.partition_key")),
				normalizeKey(target.getSpecifics().get("clickhouse.sorting_key")),
				normalizeKey(target.getSpecifics().get("clickhouse.primary_key")),
				normalizeKey(target.getSpecifics().get("clickhouse.storage_policy")),
				String.valueOf(indexSignatures(target)), String.valueOf(projectionSignatures(target)),
				String.valueOf(hasColumnTtl(target)), String.valueOf(hasDisallowedTableTtl(target)));
	}

	static String extractEngineWithArgs(Table table) {
		String full = table.getSpecifics().get("clickhouse.engine_full");
		if (full == null || full.isBlank()) {
			String engine = table.getSpecifics().get("clickhouse.engine");
			return engine == null ? "" : normalizeEngineSpec(engine);
		}
		Matcher m = ENGINE_CLAUSE_END.matcher(full);
		String prefix = m.find() ? full.substring(0, m.start()) : full;
		return normalizeEngineSpec(prefix);
	}

	private static String normalizeEngineSpec(String raw) {
		String s = raw.trim().replaceAll("\\s+", " ");
		// ReplacingMergeTree() and ReplacingMergeTree are equivalent when no args are
		// given
		if (s.endsWith("()")) {
			s = s.substring(0, s.length() - 2).trim();
		}
		return s;
	}

	static boolean hasColumnTtl(Table table) {
		if (table.getDefinition() == null || table.getDefinition().isEmpty()) {
			return false;
		}
		String ddl = stripSqlStringLiterals(String.join("\n", table.getDefinition()));
		String colBlock = extractColumnListBlock(ddl);
		if (colBlock == null || colBlock.isBlank()) {
			return false;
		}
		for (String item : splitTopLevel(colBlock, ',')) {
			if (containsTopLevelKeyword(item, TABLE_TTL_START)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Replaces the contents of every single-quoted SQL string literal with empty
	 * quotes ({@code ''}), properly handling {@code \\}, {@code \'}, and
	 * {@code ''}, while leaving backtick-quoted identifiers intact.
	 */
	static String stripSqlStringLiterals(String sql) {
		if (sql == null || sql.isEmpty()) {
			return sql;
		}
		StringBuilder out = new StringBuilder(sql.length());
		boolean inSingleQuote = false;
		boolean inBacktick = false;
		for (int i = 0; i < sql.length(); i++) {
			char c = sql.charAt(i);
			if (inSingleQuote) {
				if (c == '\\' && i + 1 < sql.length()) {
					i++; // skip escaped character (\\ or \')
				} else if (c == '\'') {
					if (i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
						i++; // skip SQL doubled quote ''
					} else {
						inSingleQuote = false;
						out.append('\'');
					}
				}
			} else if (inBacktick) {
				out.append(c);
				if (c == '`') {
					if (i + 1 < sql.length() && sql.charAt(i + 1) == '`') {
						out.append('`');
						i++;
					} else {
						inBacktick = false;
					}
				}
			} else if (c == '\'') {
				inSingleQuote = true;
				out.append('\'');
			} else if (c == '`') {
				inBacktick = true;
				out.append(c);
			} else {
				out.append(c);
			}
		}
		return out.toString();
	}

	private static String extractColumnListBlock(String ddl) {
		int open = -1;
		int depth = 0;
		boolean inSingleQuote = false;
		boolean inBacktick = false;
		for (int i = 0; i < ddl.length(); i++) {
			char c = ddl.charAt(i);
			if (c == '\'' && !inBacktick && (i == 0 || ddl.charAt(i - 1) != '\\')) {
				inSingleQuote = !inSingleQuote;
			} else if (c == '`' && !inSingleQuote) {
				inBacktick = !inBacktick;
			} else if (!inSingleQuote && !inBacktick) {
				if (c == '(') {
					if (depth == 0) {
						open = i;
					}
					depth++;
				} else if (c == ')') {
					depth--;
					if (depth == 0 && open >= 0) {
						return ddl.substring(open + 1, i);
					}
				}
			}
		}
		return null;
	}

	private static boolean containsTopLevelKeyword(String text, Pattern pattern) {
		int depth = 0;
		boolean inSingleQuote = false;
		boolean inBacktick = false;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '\'' && !inBacktick && (i == 0 || text.charAt(i - 1) != '\\')) {
				inSingleQuote = !inSingleQuote;
			} else if (c == '`' && !inSingleQuote) {
				inBacktick = !inBacktick;
			} else if (!inSingleQuote && !inBacktick) {
				if (c == '(') {
					depth++;
				} else if (c == ')') {
					depth--;
				} else if (depth == 0) {
					Matcher m = pattern.matcher(text).region(i, text.length());
					if (m.lookingAt()) {
						return true;
					}
				}
			}
		}
		return false;
	}

	static boolean hasDisallowedTableTtl(Table table) {
		String engineFull = table.getSpecifics().get("clickhouse.engine_full");
		String ttlClause = extractTableTtlClause(stripSqlStringLiterals(engineFull));
		if (ttlClause == null) {
			String explicit = table.getSpecifics().get("clickhouse.ttl");
			if (explicit != null && !explicit.isBlank()) {
				ttlClause = stripSqlStringLiterals(explicit.trim());
			}
		}
		if (ttlClause == null || ttlClause.isBlank()) {
			return false;
		}
		if (DISALLOWED_TTL_ACTION.matcher(ttlClause).find()) {
			return true;
		}
		for (String rule : splitTopLevel(ttlClause, ',')) {
			String trimmed = rule.trim();
			if (trimmed.isEmpty()) {
				continue;
			}
			// Only TO DISK, TO VOLUME, and RECOMPRESS are allowed; bare TTL (implicit
			// DELETE)
			// and GROUP BY are rejected.
			if (!ALLOWED_TTL_ACTION.matcher(trimmed).find()) {
				return true;
			}
		}
		return false;
	}

	private static String extractTableTtlClause(String engineFull) {
		if (engineFull == null || engineFull.isBlank()) {
			return null;
		}
		int depth = 0;
		boolean inQuote = false;
		for (int i = 0; i < engineFull.length(); i++) {
			char c = engineFull.charAt(i);
			if (c == '\'' && (i == 0 || engineFull.charAt(i - 1) != '\\')) {
				inQuote = !inQuote;
			} else if (!inQuote) {
				if (c == '(') {
					depth++;
				} else if (c == ')') {
					depth--;
				} else if (depth == 0) {
					Matcher m = TABLE_TTL_START.matcher(engineFull).region(i, engineFull.length());
					if (m.lookingAt()) {
						String rest = engineFull.substring(m.end()).trim();
						int settingsIdx = indexOfTopLevelSettings(rest);
						return settingsIdx >= 0 ? rest.substring(0, settingsIdx).trim() : rest;
					}
				}
			}
		}
		return null;
	}

	private static int indexOfTopLevelSettings(String text) {
		int depth = 0;
		boolean inQuote = false;
		Pattern settingsPattern = Pattern.compile("\\bSETTINGS\\b", Pattern.CASE_INSENSITIVE);
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '\'' && (i == 0 || text.charAt(i - 1) != '\\')) {
				inQuote = !inQuote;
			} else if (!inQuote) {
				if (c == '(') {
					depth++;
				} else if (c == ')') {
					depth--;
				} else if (depth == 0) {
					Matcher m = settingsPattern.matcher(text).region(i, text.length());
					if (m.lookingAt()) {
						return i;
					}
				}
			}
		}
		return -1;
	}

	private static List<String> splitTopLevel(String text, char sep) {
		List<String> result = new ArrayList<>();
		int depth = 0;
		boolean inQuote = false;
		int start = 0;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '\'' && (i == 0 || text.charAt(i - 1) != '\\')) {
				inQuote = !inQuote;
			} else if (!inQuote) {
				if (c == '(') {
					depth++;
				} else if (c == ')') {
					depth--;
				} else if (depth == 0 && c == sep) {
					result.add(text.substring(start, i));
					start = i + 1;
				}
			}
		}
		result.add(text.substring(start));
		return result;
	}

	private static List<String> columnSignatures(Table table) {
		List<String> cols = new ArrayList<>();
		for (Column col : table.getColumns()) {
			String type = col.getDataTypeName() != null ? col.getDataTypeName() : String.valueOf(col.getDataType());
			cols.add(col.getName() + ":" + type.trim());
		}
		return cols;
	}

	private static Set<String> indexSignatures(Table table) {
		Set<String> result = new TreeSet<>();
		for (Index idx : table.getIndexes()) {
			String type = normalizeKey(idx.getSpecifics().get("clickhouse.type"));
			String gran = normalizeKey(idx.getSpecifics().get("clickhouse.granularity"));
			String expr = normalizeKey(idx.getStatement() == null ? null : String.join(" ", idx.getStatement()));
			result.add(idx.getName() + "|" + type + "|" + expr + "|" + gran);
		}
		return result;
	}

	private static Set<String> projectionSignatures(Table table) {
		Set<String> result = new TreeSet<>();
		if (table.getDefinition() == null || table.getDefinition().isEmpty()) {
			return result;
		}
		String ddl = String.join("\n", table.getDefinition());
		for (var p : ClickHouseDdlParser.projections(ddl)) {
			result.add(p.name() + "|" + normalizeKey(p.body()));
		}
		return result;
	}

	private static String normalizeKey(String value) {
		return value == null ? "" : value.trim().replaceAll("\\s+", " ");
	}
}
