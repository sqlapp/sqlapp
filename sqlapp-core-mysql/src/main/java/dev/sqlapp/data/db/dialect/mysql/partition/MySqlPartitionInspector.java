/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.partition;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import dev.sqlapp.data.db.maintenance.partition.ExistingPartition;
import dev.sqlapp.data.db.maintenance.partition.IdentifierLimit;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionBoundValue;
import dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment;
import dev.sqlapp.data.db.maintenance.partition.PartitionInspector;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.Table;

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
			key = MySqlPartitionKeys.recognize(parent);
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
	public List<PartitionPlanIssue> validateExpiry(Table parent, Collection<Table> tables) {
		MySqlPartitionKeys.Key key;
		try {
			key = MySqlPartitionKeys.recognize(parent);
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
