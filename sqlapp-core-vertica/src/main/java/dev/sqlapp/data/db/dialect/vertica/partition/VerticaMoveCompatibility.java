/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.partition;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/**
 * Validates Vertica {@code MOVE_PARTITIONS_TO_TABLE} target-table existence and
 * structural compatibility before planning and execution.
 * <p>
 * Vertica auto-creates a missing target table even when 0 partitions move, so
 * target existence and {@code table_id} validation are mandatory.
 */
public final class VerticaMoveCompatibility {

	private VerticaMoveCompatibility() {
	}

	/**
	 * Resolves the target table of a {@code MOVE} policy from {@code tables}.
	 */
	public static Table resolveTarget(Table source, PartitionPolicy policy, Collection<Table> tables) {
		if (policy == null || policy.expiry() == null || policy.expiry().targetTable() == null || tables == null) {
			return null;
		}
		String[] parts = PartitionExpiry.splitTargetTable(source.getSchemaName(), policy.expiry().targetTable());
		String targetSchema = parts[0];
		String targetName = parts[1];
		for (Table t : tables) {
			if (Objects.equals(t.getSchemaName(), targetSchema) && Objects.equals(t.getName(), targetName)) {
				return t;
			}
		}
		return null;
	}

	/**
	 * Validates mandatory Vertica {@code MOVE_PARTITIONS_TO_TABLE} requirements.
	 * Vertica itself also enforces projection sort order, segmentation, and
	 * constraint compatibility at execution time (error 7119).
	 */
	public static List<String> checkCompatibility(Table source, Table target) {
		List<String> problems = new ArrayList<>();
		if (target == null) {
			problems.add("MOVE target table does not exist (Vertica would auto-create a missing target)");
			return problems;
		}
		if (Objects.equals(source.getSchemaName(), target.getSchemaName())
				&& Objects.equals(source.getName(), target.getName())) {
			problems.add("MOVE target table must differ from the source table");
			return problems;
		}
		String targetId = target.getId();
		if (targetId == null || targetId.isBlank()) {
			problems.add("MOVE target table " + target.getName() + " has no table_id");
		}
		if (source.getId() != null && source.getId().equals(targetId)) {
			problems.add("MOVE target table has the same table_id as the source table");
		}
		String targetGroupExpr = target.getSpecifics().get("PARTITION_GROUP_EXPRESSION");
		if (targetGroupExpr != null && !targetGroupExpr.isBlank()) {
			problems.add("MOVE target table " + target.getName()
					+ " uses hierarchical partitioning (GROUP BY), which is not supported");
		}

		// Columns: names, types, and NOT NULL
		List<String> srcCols = columnSignatures(source);
		List<String> dstCols = columnSignatures(target);
		if (!srcCols.equals(dstCols)) {
			problems.add("MOVE target columns differ from source: source=" + srcCols + ", target=" + dstCols);
		}

		// Partition expression (strip table-name qualifier since Vertica embeds table
		// name in partition_expression)
		String srcExpr = normalizePartitionExpression(source.getName(),
				source.getSpecifics().get("PARTITION_EXPRESSION"));
		String dstExpr = normalizePartitionExpression(target.getName(),
				target.getSpecifics().get("PARTITION_EXPRESSION"));
		if (dstExpr.isEmpty()) {
			problems.add("MOVE target table " + target.getName() + " has no PARTITION BY expression");
		} else if (!srcExpr.equals(dstExpr)) {
			problems.add("MOVE target PARTITION BY expression differs from source: source=" + srcExpr + ", target="
					+ dstExpr);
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
				String.valueOf(target.getId()), String.valueOf(columnSignatures(target)),
				normalizePartitionExpression(target.getName(), target.getSpecifics().get("PARTITION_EXPRESSION")),
				String.valueOf(target.getSpecifics().get("PARTITION_GROUP_EXPRESSION")));
	}

	/**
	 * Removes the table-name prefix embedded by Vertica in
	 * {@code v_catalog.tables.partition_expression} (e.g.
	 * {@code date_trunc('month', events.ts)} -> {@code date_trunc('month', ts)}).
	 */
	static String normalizePartitionExpression(String tableName, String expression) {
		if (expression == null || expression.isBlank()) {
			return "";
		}
		String s = expression.trim();
		if (tableName != null && !tableName.isBlank()) {
			String quoted = "\"" + tableName.replace("\"", "\"\"") + "\".";
			s = replaceOutsideSingleQuotes(s, quoted, "");
			s = replaceOutsideSingleQuotes(s, tableName + ".", "");
		}
		return s.replaceAll("\\s+", " ").trim();
	}

	private static String replaceOutsideSingleQuotes(String input, String target, String replacement) {
		if (target.isEmpty() || !input.contains(target)) {
			return input;
		}
		StringBuilder out = new StringBuilder(input.length());
		boolean inSingle = false;
		int i = 0;
		while (i < input.length()) {
			char c = input.charAt(i);
			if (c == '\'') {
				inSingle = !inSingle;
				out.append(c);
				i++;
			} else if (!inSingle && input.startsWith(target, i)) {
				// Ensure we don't match the suffix of a longer identifier
				boolean boundaryBefore = i == 0 || (!Character.isLetterOrDigit(input.charAt(i - 1))
						&& input.charAt(i - 1) != '_' && input.charAt(i - 1) != '"');
				if (boundaryBefore) {
					out.append(replacement);
					i += target.length();
				} else {
					out.append(c);
					i++;
				}
			} else {
				out.append(c);
				i++;
			}
		}
		return out.toString();
	}

	private static List<String> columnSignatures(Table table) {
		List<String> cols = new ArrayList<>();
		for (Column col : table.getColumns()) {
			String type = col.getDataTypeName() != null ? col.getDataTypeName().trim()
					: String.valueOf(col.getDataType());
			cols.add(col.getName() + ":" + type + ":notNull=" + col.isNotNull());
		}
		return cols;
	}
}
