/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.partition;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

import dev.sqlapp.data.db.maintenance.partition.ExistingPartition;
import dev.sqlapp.data.db.maintenance.partition.IdentifierLimit;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionBoundValue;
import dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionInspector;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.SubpartitionPolicy;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * Reads the {@code RANGE} partitions of an Oracle table from its partitioning.
 * Each partition has an upper bound ({@code VALUES LESS THAN}); its lower bound
 * is the upper bound of the preceding partition, and the lowest partition has
 * {@code MINVALUE}.
 */
public class OraclePartitionInspector implements PartitionInspector {

	/** Oracle 12.2+ / 18c+ identifiers are limited to 128 bytes. */
	public static final int MAX_IDENTIFIER_BYTES = 128;

	@Override
	public List<PartitionPlanIssue> validateTable(Table parent, Collection<Table> tables) {
		Partitioning partitioning = parent.getPartitioning();
		if (partitioning == null) {
			return List.of();
		}
		List<PartitionPlanIssue> issues = new ArrayList<>();
		if (partitioning.getSubPartitioningType() != null
				&& partitioning.getSubPartitioningType() != PartitioningType.Hash) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"Oracle partition maintenance does not support " + partitioning.getSubPartitioningType()
							+ " subpartitioning"));
		}
		if (!CommonUtils.isEmpty(partitioning.getSpecifics().get("INTERVAL"))
				|| !CommonUtils.isEmpty(partitioning.getSpecifics().get("oracle.partition.interval"))) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"Oracle interval-partitioned tables are managed by the database and not by partition maintenance"));
		}
		if (parent.isCompression()) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"Oracle partition maintenance does not support table-level compressed partitioned tables"));
		}
		return issues;
	}

	@Override
	public List<PartitionPlanIssue> validateSubpartitionedExpiry(Table parent, PartitionPolicy policy,
			Collection<Table> tables) {
		PartitionExpiry expiry = policy.expiry();
		if (expiry == null) {
			return List.of();
		}
		if (expiry.action() == PartitionExpiry.Action.DROP_PARTITION) {
			return List.of();
		}
		return List.of(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
				PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
				"Oracle does not support DETACH on subpartitioned tables; use expiry.action: DROP_PARTITION "
						+ "(with PARTITION_DROP allowed) on " + policy.id()));
	}

	@Override
	public List<PartitionPlanIssue> validateInitialization(Table table, PartitionPolicy policy,
			Collection<Table> tables) {
		List<PartitionPlanIssue> issues = new ArrayList<>();
		if (table.isCompression()) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"Oracle partition maintenance does not support table-level compressed tables"));
		}
		Column keyCol = findColumn(table, policy.partitionBy());
		if (keyCol != null && OraclePartitionKeys.forInitialization(keyCol) == null) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_KEY, null, null,
					"Oracle empty-table initialization supports DATE and TIMESTAMP columns, not "
							+ keyCol.getDataType() + " on " + keyCol.getName()));
		}
		issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.WARNING,
				PartitionPlanIssue.Code.INITIALIZATION_BLOCKED, null, null,
				"Oracle ALTER TABLE ... MODIFY PARTITION BY performs an implicit COMMIT before executing, which "
						+ "releases preceding table locks; ensure no concurrent writers insert into " + table.getName()
						+ " during initialization."));
		return issues;
	}

	@Override
	public List<PartitionPlanIssue> validateExistingPartitioning(Table parent, PartitionPolicy policy,
			PartitionKey resolvedKey) {
		Partitioning partitioning = parent.getPartitioning();
		if (partitioning == null) {
			return List.of();
		}
		List<PartitionPlanIssue> issues = new ArrayList<>();
		SubpartitionPolicy expected = policy.subpartitionBy();
		PartitioningType actualSubType = partitioning.getSubPartitioningType();
		if (expected == null) {
			if (actualSubType != null) {
				issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
						PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
						"Table " + parent.getName() + " has " + actualSubType
								+ " subpartitions; specify subpartitionBy in the policy to manage HASH subpartitions"));
			}
			return issues;
		}
		if (actualSubType != PartitioningType.Hash) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR, PartitionPlanIssue.Code.KEY_MISMATCH,
					null, null, "Policy subpartitionBy expects HASH on " + parent.getName() + ", but table has "
							+ (actualSubType == null ? "no subpartitioning" : actualSubType)));
			return issues;
		}
		String actualCol = null;
		if (partitioning.getSubPartitioningColumns().size() == 1) {
			ReferenceColumn rc = partitioning.getSubPartitioningColumns().get(0);
			if (!rc.isExpression()) {
				actualCol = rc.getName();
			}
		}
		String expectedColumn;
		try {
			expectedColumn = expected.resolveColumn(parent).getName();
		} catch (IllegalArgumentException e) {
			return List.of(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.KEY_MISMATCH, null, null, e.getMessage()));
		}
		if (!expectedColumn.equals(actualCol)) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR, PartitionPlanIssue.Code.KEY_MISMATCH,
					null, null, "Policy subpartitionBy.column expects " + expected.column() + " on " + parent.getName()
							+ ", but table subpartitions on " + actualCol));
		}
		Integer actualCount = null;
		for (Partition p : partitioning.getPartitions()) {
			if (!p.getSubPartitions().isEmpty()) {
				int count = p.getSubPartitions().size();
				if (actualCount == null) {
					actualCount = count;
				} else if (actualCount != count) {
					issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
							PartitionPlanIssue.Code.KEY_MISMATCH, p.getName(), null,
							"Partition " + p.getName() + " has " + count + " subpartitions, expected "
									+ expected.count()));
				}
			}
		}
		if (actualCount == null && partitioning.getSubPartitionSize() != null) {
			actualCount = partitioning.getSubPartitionSize();
		}
		if (actualCount != null && actualCount != expected.count()) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR, PartitionPlanIssue.Code.KEY_MISMATCH,
					null, null, "Policy subpartitionBy.count expects " + expected.count() + " on " + parent.getName()
							+ ", but table has " + actualCount + " subpartitions per partition"));
		}
		return issues;
	}

	private static Column findColumn(Table table, String name) {
		Column col = table.getColumns().get(name);
		if (col != null) {
			return col;
		}
		for (Column candidate : table.getColumns()) {
			if (candidate.getName() != null && candidate.getName().equalsIgnoreCase(name)) {
				return candidate;
			}
		}
		return null;
	}

	@Override
	public List<ExistingPartition> partitionsOf(Table parent, Collection<Table> tables) {
		Partitioning partitioning = parent.getPartitioning();
		List<ExistingPartition> result = new ArrayList<>();
		if (partitioning == null) {
			return result;
		}
		OraclePartitionKeys.Key key;
		try {
			key = OraclePartitionKeys.recognize(parent, true);
		} catch (PartitionKey.UnsupportedKeyException e) {
			key = null;
		}
		// A standalone table with the same name as a partition indicates an interrupted
		// detach.
		Set<String> tableNames = new HashSet<>();
		if (tables != null) {
			for (Table table : tables) {
				if (Objects.equals(normalizeSchema(table.getSchemaName()), normalizeSchema(parent.getSchemaName()))
						&& table.getName() != null) {
					tableNames.add(table.getName().toUpperCase(Locale.ROOT));
				}
			}
		}
		PartitionBoundValue lower = PartitionBoundValue.minValue();
		for (Partition partition : partitioning.getPartitions()) {
			boolean pending = partition.getName() != null
					&& tableNames.contains(partition.getName().toUpperCase(Locale.ROOT));
			String description = partition.getHighValue();
			if (key == null || description == null) {
				result.add(new ExistingPartition(parent.getSchemaName(), partition.getName(),
						PartitionBound.unknown(description)));
				continue;
			}
			PartitionBoundValue upper;
			if ("MAXVALUE".equalsIgnoreCase(description.trim())) {
				upper = PartitionBoundValue.maxValue();
			} else {
				try {
					upper = PartitionBoundValue.of(key.toLiteral(description));
				} catch (IllegalArgumentException e) {
					result.add(new ExistingPartition(parent.getSchemaName(), partition.getName(),
							PartitionBound.unknown(description)));
					lower = null;
					continue;
				}
			}
			if (lower == null) {
				result.add(new ExistingPartition(parent.getSchemaName(), partition.getName(),
						PartitionBound.unknown(description)));
			} else {
				result.add(new ExistingPartition(parent.getSchemaName(), partition.getName(),
						PartitionBound.range(List.of(lower), List.of(upper), "VALUES LESS THAN (" + description + ")"),
						ExistingPartition.Kind.TABLE, pending));
			}
			lower = upper;
		}
		return result;
	}

	@Override
	public PartitionEnvironment observe(Connection connection) throws SQLException {
		DatabaseMetaData metaData = connection.getMetaData();
		return new PartitionEnvironment(metaData.getDatabaseProductName(), metaData.getDatabaseProductVersion(),
				IdentifierLimit.bytes(MAX_IDENTIFIER_BYTES, StandardCharsets.UTF_8), null,
				!OraclePartitionApplySupport.isDbmsLockAvailable(connection));
	}

	private static String normalizeSchema(String schemaName) {
		return schemaName == null ? null : schemaName.toUpperCase(Locale.ROOT);
	}
}
