/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.partition;

import java.util.Collection;
import java.util.List;

import dev.sqlapp.data.db.dialect.mysql.partition.MySqlPartitionInspector;
import dev.sqlapp.data.db.dialect.mysql.partition.MySqlPartitionKeys;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.schemas.Table;

/**
 * Reads RANGE and RANGE COLUMNS partitions of an OceanBase MySQL-mode table.
 */
public class OceanBaseMySqlPartitionInspector extends MySqlPartitionInspector {
	/** Creates the inspector. */
	public OceanBaseMySqlPartitionInspector() {
	}

	@Override
	public List<PartitionPlanIssue> validateExpiry(final Table parent, final Collection<Table> tables) {
		final MySqlPartitionKeys.Key key;
		try {
			key = MySqlPartitionKeys.recognize(parent, true);
		} catch (final PartitionKey.UnsupportedKeyException e) {
			return List.of();
		}
		if (key.column() == null || key.column().isNotNull()) {
			return List.of();
		}
		return List.of(new PartitionPlanIssue(PartitionPlanIssue.Severity.WARNING,
				PartitionPlanIssue.Code.NULL_KEY_IN_LOWEST_PARTITION, null, null,
				"The partition key column " + key.column().getName()
						+ " allows NULL. OceanBase keeps rows whose key is NULL in the lowest partition; they are not"
						+ " expired, so the lowest partition is not dropped while it holds any. Declare the column"
						+ " NOT NULL, or give those rows a key value."));
	}
}
