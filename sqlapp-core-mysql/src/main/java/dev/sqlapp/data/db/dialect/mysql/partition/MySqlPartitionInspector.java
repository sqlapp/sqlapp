/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.partition;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
import dev.sqlapp.data.schemas.Constraint;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.IndexType;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * Reads the RANGE partitions of a MySQL table from its partitioning. A
 * partition has only an upper bound ({@code VALUES LESS THAN}); its lower bound
 * is the upper bound of the partition before it, and the lowest partition has
 * none ({@code MINVALUE}). Bounds are given as dates, converted from the values
 * that the key stores. See {@code docs/development/partition-mysql.md}.
 */
public class MySqlPartitionInspector implements PartitionInspector {

	/** MySQL identifiers, partition names included, have at most 64 characters. */
	public static final int MAX_IDENTIFIER_CHARACTERS = 64;

	@Override
	public List<ExistingPartition> partitionsOf(Table parent, Collection<Table> tables) {
		Partitioning partitioning = parent.getPartitioning();
		List<ExistingPartition> result = new ArrayList<>();
		if (partitioning == null) {
			return result;
		}
		MySqlPartitionKeys.Key key;
		try {
			key = MySqlPartitionKeys.recognize(parent, true);
		} catch (PartitionKey.UnsupportedKeyException e) {
			key = null;
		}
		// a table with the name of a partition is the table of a detach that did not
		// finish
		java.util.Set<String> names = new java.util.HashSet<>();
		for (Table table : tables) {
			if (java.util.Objects.equals(table.getSchemaName(), parent.getSchemaName())) {
				names.add(table.getName());
			}
		}
		PartitionBoundValue lower = PartitionBoundValue.minValue();
		for (Partition partition : partitioning.getPartitions()) {
			boolean pending = names.contains(partition.getName());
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
				// the bound before could not be read, so this lower bound is not known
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

	/**
	 * Warns when the key column allows {@code NULL}: MySQL keeps rows whose key is
	 * {@code NULL} in the lowest partition, which is detached when it expires. The
	 * apply checks the rows under the table lock and does not detach the lowest
	 * partition while it holds any
	 * ({@code MySqlPartitionApplySupport#executeDetach}).
	 */
	@Override
	public List<PartitionPlanIssue> validateInitialization(Table table, PartitionPolicy policy,
			Collection<Table> tables) {
		List<PartitionPlanIssue> issues = new ArrayList<>();
		Set<String> requiredKeyCols = new LinkedHashSet<>();
		requiredKeyCols.add(policy.partitionBy());
		if (policy.subpartitionBy() != null) {
			requiredKeyCols.add(policy.subpartitionBy().column());
			Column subCol = findColumn(table, policy.subpartitionBy().column());
			if (subCol != null && MySqlPartitionKeys.resolveSubpartitionMethod(subCol) == null) {
				issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
						PartitionPlanIssue.Code.UNSUPPORTED_KEY, null, null,
						"MySQL/MariaDB subpartitioning does not support column " + subCol.getName() + " ("
								+ (subCol.getDataTypeName() != null ? subCol.getDataTypeName() : subCol.getDataType())
								+ "); TEXT, BLOB, JSON and spatial types cannot be used as HASH/KEY subpartition keys"));
			}
		}
		String engine = table.getSpecifics().get("ENGINE");
		if (engine != null && !engine.isBlank()) {
			String upper = engine.trim().toUpperCase(Locale.ROOT);
			if (!upper.equals("INNODB") && !upper.equals("NDB") && !upper.equals("NDBCLUSTER")
					&& !upper.equals("MYISAM") && !upper.equals("ARIA") && !upper.equals("MEMORY")
					&& !upper.equals("ARCHIVE")) {
				issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
						PartitionPlanIssue.Code.INITIALIZATION_BLOCKED, null, null,
						"Storage engine " + engine + " on " + table.getName() + " does not support partitioning"));
			}
		}
		for (Constraint constraint : table.getConstraints()) {
			if (constraint instanceof UniqueConstraint uc) {
				checkUniqueIncludesKeys(uc.isPrimaryKey() ? "PRIMARY KEY" : "UNIQUE constraint " + uc.getName(),
						uc.getColumns(), requiredKeyCols, table.getName(), issues);
			} else if (constraint instanceof ForeignKeyConstraint fk) {
				issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
						PartitionPlanIssue.Code.INITIALIZATION_BLOCKED, null, null,
						"MySQL/MariaDB does not allow foreign keys on partitioned tables: " + fk.getName() + " on "
								+ table.getName()));
			}
		}
		for (Index index : table.getIndexes()) {
			if (index.isUnique()) {
				checkUniqueIncludesKeys("UNIQUE index " + index.getName(), index.getColumns(), requiredKeyCols,
						table.getName(), issues);
			}
			if (index.getIndexType() == IndexType.FullText || index.getIndexType() == IndexType.Spatial) {
				issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
						PartitionPlanIssue.Code.INITIALIZATION_BLOCKED, null, null,
						"MySQL/MariaDB does not allow " + index.getIndexType() + " indexes on partitioned tables: "
								+ index.getName() + " on " + table.getName()));
			}
		}
		if (tables != null) {
			for (Table other : tables) {
				if (other == table) {
					continue;
				}
				for (Constraint constraint : other.getConstraints()) {
					if (constraint instanceof ForeignKeyConstraint fk && references(fk, table)) {
						issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
								PartitionPlanIssue.Code.INITIALIZATION_BLOCKED, null, null,
								"MySQL/MariaDB does not allow foreign keys referencing a partitioned table: "
										+ fk.getName() + " on " + other.getName()));
					}
				}
			}
		}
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
								+ " subpartitions; specify subpartitionBy in the policy to manage it"));
			}
			return issues;
		}
		if (!MySqlPartitionKeys.isSupportedSubpartitionType(actualSubType)) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR, PartitionPlanIssue.Code.KEY_MISMATCH,
					null, null, "Policy subpartitionBy expects HASH or KEY on " + parent.getName() + ", but table has "
							+ (actualSubType == null ? "no subpartitioning" : actualSubType)));
			return issues;
		}
		String actualSubCol = null;
		if (!partitioning.getSubPartitioningColumns().isEmpty()) {
			ReferenceColumn rc = partitioning.getSubPartitioningColumns().get(0);
			actualSubCol = rc.isExpression() ? rc.getExpression() : rc.getName();
			if (actualSubCol != null) {
				actualSubCol = actualSubCol.replace("`", "").trim();
			}
		}
		if (actualSubCol == null || !actualSubCol.equalsIgnoreCase(expected.column())) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR, PartitionPlanIssue.Code.KEY_MISMATCH,
					null, null, "Policy subpartitionBy.column expects " + expected.column() + " on " + parent.getName()
							+ ", but table subpartitions on " + actualSubCol));
		}
		// MySqlTableReader does not populate subPartitionSize; count actual
		// subpartitions per partition when present.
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

	private static void checkUniqueIncludesKeys(String label, Iterable<ReferenceColumn> columns,
			Set<String> requiredKeyCols, String tableName, List<PartitionPlanIssue> issues) {
		Set<String> present = new LinkedHashSet<>();
		List<String> presentNames = new ArrayList<>();
		for (ReferenceColumn rc : columns) {
			if (rc.getName() != null) {
				present.add(rc.getName().toLowerCase(Locale.ROOT));
				presentNames.add(rc.getName());
			}
		}
		List<String> missing = new ArrayList<>();
		for (String req : requiredKeyCols) {
			if (!present.contains(req.toLowerCase(Locale.ROOT))) {
				missing.add(req);
			}
		}
		if (!missing.isEmpty()) {
			List<String> suggested = new ArrayList<>(presentNames);
			suggested.addAll(missing);
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.INITIALIZATION_BLOCKED, null, null,
					label + " on " + tableName + " must include partition key column(s) " + missing
							+ "; suggested key: (" + String.join(", ", suggested) + ")"));
		}
	}

	private static boolean references(ForeignKeyConstraint fk, Table target) {
		if (fk.getRelatedTableName() == null || !fk.getRelatedTableName().equalsIgnoreCase(target.getName())) {
			return false;
		}
		String fkSchema = fk.getRelatedTableSchemaName();
		return fkSchema == null || target.getSchemaName() == null
				|| fkSchema.equalsIgnoreCase(target.getSchemaName());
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
				"MySQL/MariaDB does not support DETACH on subpartitioned tables; use expiry.action: DROP_PARTITION "
						+ "(with PARTITION_DROP allowed) on " + policy.id()));
	}

	@Override
	public List<PartitionPlanIssue> validateExpiry(Table parent, Collection<Table> tables) {
		MySqlPartitionKeys.Key key;
		try {
			key = MySqlPartitionKeys.recognize(parent, true);
		} catch (PartitionKey.UnsupportedKeyException e) {
			return List.of();
		}
		if (key.column() == null || key.column().isNotNull()) {
			return List.of();
		}
		return List.of(new PartitionPlanIssue(PartitionPlanIssue.Severity.WARNING,
				PartitionPlanIssue.Code.NULL_KEY_IN_LOWEST_PARTITION, null, null,
				"The partition key column " + key.column().getName() + " allows NULL. MySQL keeps rows whose key is "
						+ "NULL in the lowest partition; they are not expired, so the lowest partition is not detached "
						+ "while it holds any. Declare the column NOT NULL, or give those rows a key value."));
	}

	@Override
	public PartitionEnvironment observe(Connection connection) throws SQLException {
		DatabaseMetaData metaData = connection.getMetaData();
		return new PartitionEnvironment(metaData.getDatabaseProductName(), metaData.getDatabaseProductVersion(),
				IdentifierLimit.characters(MAX_IDENTIFIER_CHARACTERS));
	}
}
