/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.partition;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import dev.sqlapp.data.db.maintenance.partition.ExistingPartition;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionInspector;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue.Code;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue.Severity;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.schemas.Table;

/**
 * Inspects Vertica 25.1+ expression-partitioned tables and their active
 * partitions from {@code v_catalog.tables} and {@code v_monitor.partitions}.
 */
public class VerticaPartitionInspector implements PartitionInspector {

	/**
	 * Specifics key carrying active non-empty {@code partition_key}s read in batch.
	 */
	public static final String ACTIVE_PARTITIONS_KEY = "vertica.active_partitions";

	/**
	 * Specifics key set to {@code "true"} when {@code v_monitor.partitions}
	 * contains an empty {@code partition_key} (table altered without
	 * {@code REORGANIZE}).
	 */
	public static final String HAS_EMPTY_PARTITION_KEY = "vertica.has_empty_partition_key";

	@Override
	public boolean isAutoPartitioned(Table parent) {
		return true;
	}

	@Override
	public String partitionExpression(Table parent) {
		return parent.getSpecifics().get("PARTITION_EXPRESSION");
	}

	@Override
	public List<PartitionPlanIssue> validateTable(Table parent, Collection<Table> tables) {
		List<PartitionPlanIssue> issues = new ArrayList<>();
		if (parent.getId() == null || parent.getId().isBlank()) {
			issues.add(new PartitionPlanIssue(Severity.ERROR, Code.UNSUPPORTED_OPERATION, null, null,
					"Vertica table_id is unavailable for " + parent.getName()));
			return issues;
		}
		String groupExpr = parent.getSpecifics().get("PARTITION_GROUP_EXPRESSION");
		if (groupExpr != null && !groupExpr.isBlank()) {
			issues.add(new PartitionPlanIssue(Severity.ERROR, Code.UNSUPPORTED_KEY, null, null,
					"Vertica hierarchical partitioning (GROUP BY) is not supported: " + groupExpr));
			return issues;
		}
		String expr = partitionExpression(parent);
		if (expr == null || expr.isBlank()) {
			issues.add(new PartitionPlanIssue(Severity.ERROR, Code.NOT_RANGE_PARTITIONED, null, null,
					"Vertica table has no PARTITION BY expression: " + parent.getName()));
		}
		return issues;
	}

	@Override
	public List<PartitionPlanIssue> validateExpiry(Table parent, PartitionPolicy policy, Collection<Table> tables) {
		if (policy == null || policy.expiry() == null || policy.expiry().action() != PartitionExpiry.Action.MOVE) {
			return List.of();
		}
		Table target = VerticaMoveCompatibility.resolveTarget(parent, policy, tables);
		List<String> problems = VerticaMoveCompatibility.checkCompatibility(parent, target);
		if (problems.isEmpty()) {
			return List.of();
		}
		List<PartitionPlanIssue> issues = new ArrayList<>();
		for (String problem : problems) {
			issues.add(new PartitionPlanIssue(Severity.ERROR, Code.MOVE_TARGET_INCOMPATIBLE, null, null, problem));
		}
		return issues;
	}

	@Override
	public String moveTargetFingerprint(Table parent, PartitionPolicy policy, Collection<Table> tables) {
		Table target = VerticaMoveCompatibility.resolveTarget(parent, policy, tables);
		return VerticaMoveCompatibility.targetFingerprint(target);
	}

	@Override
	public List<ExistingPartition> partitionsOf(Table parent, Collection<Table> tables) {
		String raw = parent.getSpecifics().get(ACTIVE_PARTITIONS_KEY);
		boolean hasEmpty = "true".equals(parent.getSpecifics().get(HAS_EMPTY_PARTITION_KEY));
		if ((raw == null || raw.isBlank()) && !hasEmpty) {
			return List.of();
		}
		VerticaPartitionKeys.Resolved resolved;
		try {
			resolved = VerticaPartitionKeys.recognize(parent);
		} catch (PartitionKey.UnsupportedKeyException e) {
			resolved = null;
		}
		List<ExistingPartition> result = new ArrayList<>();
		if (hasEmpty) {
			result.add(new ExistingPartition(parent.getSchemaName(), "", PartitionBound.unknown(""),
					ExistingPartition.Kind.TABLE, false));
		}
		if (raw != null && !raw.isBlank()) {
			for (String line : raw.split("\n")) {
				if (line.isBlank()) {
					continue;
				}
				PartitionBound bound;
				if (resolved == null) {
					bound = PartitionBound.unknown(line);
				} else {
					try {
						bound = resolved.parseBound(line);
					} catch (IllegalArgumentException e) {
						bound = PartitionBound.unknown(line);
					}
				}
				result.add(new ExistingPartition(parent.getSchemaName(), line, bound, ExistingPartition.Kind.TABLE,
						false));
			}
		}
		return result;
	}

	@Override
	public PartitionEnvironment observe(Connection connection) throws SQLException {
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT version()")) {
			if (rs.next()) {
				return new PartitionEnvironment("Vertica", rs.getString(1), null, null);
			}
		}
		return PartitionInspector.super.observe(connection);
	}
}
