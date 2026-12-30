/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.partition;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.maintenance.partition.ExistingPartition;
import dev.sqlapp.data.db.maintenance.partition.IdentifierLimit;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionBoundValue;
import dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment;
import dev.sqlapp.data.db.maintenance.partition.PartitionInspector;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.Table;

/**
 * Reads the {@code RANGE} partitions of an IBM Db2 LUW (11.5 / 12.1) table from
 * its schema metadata.
 * <p>
 * Db2 range partitions carry explicit lower and upper bounds
 * ({@code STARTING FROM ... ENDING AT ...}) with independent inclusivity flags.
 * Only standard half-open ranges ({@code [low, high)}, i.e.
 * {@code LOWINCLUSIVE='Y'} or {@code MINVALUE} and {@code HIGHINCLUSIVE='N'} or
 * {@code MAXVALUE}) are accepted; non-half-open finite bounds are reported as
 * unreadable so boundaries are never guessed.
 * </p>
 */
public class Db2PartitionInspector implements PartitionInspector {

	/** Db2 LUW schema, table, and partition names are limited to 128 bytes. */
	public static final int MAX_IDENTIFIER_BYTES = 128;

	/**
	 * {@code SYSCAT.DATAPARTITIONS.STATUS} values indicating asynchronous partition
	 * detach cleanup is in progress (the partition is already logically detached).
	 */
	private static final Set<String> DETACHING_STATUSES = Set.of("L", "D", "I");

	@Override
	public List<PartitionPlanIssue> validateInitialization(Table table, PartitionPolicy policy,
			Collection<Table> tables) {
		List<PartitionPlanIssue> issues = new ArrayList<>();
		if ("C".equalsIgnoreCase(table.getSpecifics().get("TABLEORG"))) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"Db2 partition maintenance does not support column-organized tables"));
		}
		if (!table.getConstraints().getForeignKeyConstraints().isEmpty()) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.INITIALIZATION_BLOCKED, null, null,
					"Db2 empty-table initialization recreates the table and cannot proceed when outgoing foreign keys exist on "
							+ table.getName()));
		}
		if (tables != null) {
			for (Table other : tables) {
				if (other == table) {
					continue;
				}
				for (ForeignKeyConstraint fk : other.getConstraints().getForeignKeyConstraints()) {
					if (fk.getRelatedTable() != null && table.getName().equalsIgnoreCase(fk.getRelatedTable().getName())
							&& (table.getSchemaName() == null || fk.getRelatedTable().getSchemaName() == null
									|| table.getSchemaName().equalsIgnoreCase(fk.getRelatedTable().getSchemaName()))) {
						issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
								PartitionPlanIssue.Code.INITIALIZATION_BLOCKED, null, null,
								"Db2 empty-table initialization cannot proceed while foreign key " + fk.getName()
										+ " on " + other.getName() + " references " + table.getName()));
					}
				}
			}
		}
		return issues;
	}

	@Override
	public List<PartitionPlanIssue> validateTable(Table parent, Collection<Table> tables) {
		Partitioning partitioning = parent.getPartitioning();
		if (partitioning == null) {
			return List.of();
		}
		List<PartitionPlanIssue> issues = new ArrayList<>();
		if (partitioning.getSubPartitioningType() != null || !partitioning.getSubPartitioningColumns().isEmpty()) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"Db2 partition maintenance does not support composite partitioning"));
		}
		if ("C".equalsIgnoreCase(parent.getSpecifics().get("TABLEORG"))) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"Db2 partition maintenance does not support column-organized tables"));
		}
		for (Partition partition : partitioning.getPartitions()) {
			String status = partition.getSpecifics().get("STATUS");
			if ("A".equalsIgnoreCase(status)) {
				issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
						PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, partition.getName(), null,
						"Partition " + partition.getName()
								+ " is in ATTACH-pending state (STATUS='A'); run SET INTEGRITY before partition maintenance"));
			}
		}
		return issues;
	}

	@Override
	public List<ExistingPartition> partitionsOf(Table parent, Collection<Table> tables) {
		Partitioning partitioning = parent.getPartitioning();
		List<ExistingPartition> result = new ArrayList<>();
		if (partitioning == null) {
			return result;
		}
		Db2PartitionKeys.Key key;
		try {
			key = Db2PartitionKeys.recognize(parent);
		} catch (PartitionKey.UnsupportedKeyException e) {
			key = null;
		}
		for (Partition partition : partitioning.getPartitions()) {
			String status = partition.getSpecifics().get("STATUS");
			if (status != null && DETACHING_STATUSES.contains(status.toUpperCase(java.util.Locale.ROOT))) {
				// Logically detached partition awaiting background APD cleanup is no longer
				// active
				continue;
			}
			String lowRaw = partition.getLowValue();
			String highRaw = partition.getHighValue();
			String expr = describeBound(partition);
			if (key == null || lowRaw == null || highRaw == null) {
				result.add(new ExistingPartition(parent.getSchemaName(), partition.getName(),
						PartitionBound.unknown(expr)));
				continue;
			}
			boolean lowInfinite = isMinValue(lowRaw);
			boolean highInfinite = isMaxValue(highRaw);
			if ((!lowInfinite && !partition.isLowValueInclusive())
					|| (!highInfinite && partition.isHighValueInclusive())) {
				result.add(new ExistingPartition(parent.getSchemaName(), partition.getName(),
						PartitionBound.unknown(expr + " (requires INCLUSIVE lower and EXCLUSIVE upper bound)")));
				continue;
			}
			try {
				PartitionBoundValue lower = lowInfinite ? PartitionBoundValue.minValue()
						: PartitionBoundValue.of(key.toLiteral(lowRaw));
				PartitionBoundValue upper = highInfinite ? PartitionBoundValue.maxValue()
						: PartitionBoundValue.of(key.toLiteral(highRaw));
				result.add(new ExistingPartition(parent.getSchemaName(), partition.getName(),
						PartitionBound.range(List.of(lower), List.of(upper), expr), ExistingPartition.Kind.TABLE,
						false));
			} catch (IllegalArgumentException e) {
				result.add(new ExistingPartition(parent.getSchemaName(), partition.getName(),
						PartitionBound.unknown(expr)));
			}
		}
		return result;
	}

	@Override
	public PartitionEnvironment observe(Connection connection) throws SQLException {
		DatabaseMetaData metaData = connection.getMetaData();
		return new PartitionEnvironment(metaData.getDatabaseProductName(), metaData.getDatabaseProductVersion(),
				IdentifierLimit.bytes(MAX_IDENTIFIER_BYTES, StandardCharsets.UTF_8), null,
				!Db2PartitionApplySupport.isDbmsLockAvailable(connection));
	}

	private static boolean isMinValue(String raw) {
		return "MINVALUE".equalsIgnoreCase(raw.trim());
	}

	private static boolean isMaxValue(String raw) {
		return "MAXVALUE".equalsIgnoreCase(raw.trim());
	}

	private static String describeBound(Partition partition) {
		String low = partition.getLowValue();
		String high = partition.getHighValue();
		String lowClause = "STARTING FROM (" + low + ")"
				+ (low != null && !isMinValue(low) ? (partition.isLowValueInclusive() ? " INCLUSIVE" : " EXCLUSIVE")
						: "");
		String highClause = "ENDING AT (" + high + ")"
				+ (high != null && !isMaxValue(high) ? (partition.isHighValueInclusive() ? " INCLUSIVE" : " EXCLUSIVE")
						: "");
		return lowClause + " " + highClause;
	}
}
