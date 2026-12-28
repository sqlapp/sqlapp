/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.partition;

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
import dev.sqlapp.data.db.maintenance.partition.PartitionInspector;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue.Code;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue.Severity;
import dev.sqlapp.data.schemas.Table;

/**
 * Inspects ClickHouse {@code MergeTree} partitioned tables and their active
 * partitions from {@code system.parts}.
 */
public class ClickHousePartitionInspector implements PartitionInspector {

	/** Specifics key carrying encoded active partitions read in batch. */
	public static final String ACTIVE_PARTITIONS_KEY = "clickhouse.active_partitions";

	/** Specifics key carrying observed {@code serverTimeZone()}. */
	public static final String SERVER_TIME_ZONE_KEY = "clickhouse.server_time_zone";

	/** Specifics key carrying {@code toString(uuid)} from {@code system.tables}. */
	public static final String TABLE_UUID_KEY = "clickhouse.table_uuid";

	/** All-zero UUID used by ClickHouse {@code Ordinary} databases. */
	public static final String ZERO_UUID = "00000000-0000-0000-0000-000000000000";

	@Override
	public boolean isAutoPartitioned(Table parent) {
		return true;
	}

	@Override
	public String partitionExpression(Table parent) {
		String expr = parent.getSpecifics().get("clickhouse.partition_key");
		if (expr == null || expr.isBlank()) {
			expr = parent.getSpecifics().get("clickhouse.partition_by");
		}
		return expr;
	}

	@Override
	public List<PartitionPlanIssue> validateTable(Table parent, Collection<Table> tables) {
		List<PartitionPlanIssue> issues = new ArrayList<>();
		String engine = parent.getSpecifics().get("clickhouse.engine");
		if (engine == null || engine.isBlank()) {
			issues.add(new PartitionPlanIssue(Severity.ERROR, Code.UNSUPPORTED_OPERATION, null, null,
					"ClickHouse table engine is unknown for " + parent.getName()));
			return issues;
		}
		if (engine.startsWith("Replicated") || engine.startsWith("Shared") || !engine.endsWith("MergeTree")) {
			issues.add(new PartitionPlanIssue(Severity.ERROR, Code.UNSUPPORTED_OPERATION, null, null,
					"ClickHouse partition maintenance v1 supports non-replicated MergeTree engines only, not "
							+ engine));
			return issues;
		}
		String uuid = parent.getSpecifics().get(TABLE_UUID_KEY);
		if (ZERO_UUID.equals(uuid)) {
			issues.add(new PartitionPlanIssue(Severity.ERROR, Code.UNSUPPORTED_OPERATION, null, null,
					"ClickHouse tables with an all-zero UUID (Ordinary database engine) are not supported: "
							+ parent.getName()));
			return issues;
		}
		String partitionKey = partitionExpression(parent);
		if (partitionKey == null || partitionKey.isBlank()) {
			issues.add(new PartitionPlanIssue(Severity.ERROR, Code.NOT_RANGE_PARTITIONED, null, null,
					"ClickHouse table has no PARTITION BY expression: " + parent.getName()));
		}
		return issues;
	}

	@Override
	public List<PartitionPlanIssue> validateExpiry(Table parent, dev.sqlapp.data.db.maintenance.partition.PartitionPolicy policy,
			Collection<Table> tables) {
		if (policy == null || policy.expiry() == null
				|| policy.expiry().action() != dev.sqlapp.data.db.maintenance.partition.PartitionExpiry.Action.MOVE) {
			return List.of();
		}
		Table target = ClickHouseMoveCompatibility.resolveTarget(parent, policy, tables);
		List<String> problems = ClickHouseMoveCompatibility.checkCompatibility(parent, target);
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
	public String moveTargetFingerprint(Table parent, dev.sqlapp.data.db.maintenance.partition.PartitionPolicy policy,
			Collection<Table> tables) {
		Table target = ClickHouseMoveCompatibility.resolveTarget(parent, policy, tables);
		return ClickHouseMoveCompatibility.targetFingerprint(target);
	}

	@Override
	public List<ExistingPartition> partitionsOf(Table parent, Collection<Table> tables) {
		String raw = parent.getSpecifics().get(ACTIVE_PARTITIONS_KEY);
		if (raw == null || raw.isBlank()) {
			return List.of();
		}
		String serverTimeZone = parent.getSpecifics().get(SERVER_TIME_ZONE_KEY);
		ClickHousePartitionKeys.Resolved resolved;
		try {
			resolved = ClickHousePartitionKeys.recognize(parent, serverTimeZone);
		} catch (PartitionKey.UnsupportedKeyException e) {
			resolved = null;
		}
		List<ExistingPartition> result = new ArrayList<>();
		for (String line : raw.split("\n")) {
			if (line.isBlank()) {
				continue;
			}
			String[] parts = line.split("\t", -1);
			String partitionId = parts[0];
			String partitionDisplay = parts.length > 1 ? parts[1] : partitionId;
			PartitionBound bound;
			if (resolved == null) {
				bound = PartitionBound.unknown(partitionId);
			} else {
				try {
					bound = resolved.parseBound(partitionId, partitionDisplay);
				} catch (IllegalArgumentException e) {
					bound = PartitionBound.unknown(partitionId);
				}
			}
			result.add(new ExistingPartition(parent.getSchemaName(), partitionId, bound, ExistingPartition.Kind.TABLE,
					false));
		}
		return result;
	}

	@Override
	public PartitionEnvironment observe(Connection connection) throws SQLException {
		try (Statement statement = connection.createStatement();
				ResultSet rs = statement.executeQuery("SELECT version(), serverTimeZone()")) {
			if (rs.next()) {
				return new PartitionEnvironment("ClickHouse", rs.getString(1), null, rs.getString(2));
			}
		}
		return PartitionInspector.super.observe(connection);
	}
}
