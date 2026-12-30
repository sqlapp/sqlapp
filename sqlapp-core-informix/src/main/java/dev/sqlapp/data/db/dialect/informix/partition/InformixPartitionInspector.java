/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.partition;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import dev.sqlapp.data.db.dialect.informix.metadata.InformixTableReader;
import dev.sqlapp.data.db.maintenance.partition.ExistingPartition;
import dev.sqlapp.data.db.maintenance.partition.IdentifierLimit;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment;
import dev.sqlapp.data.db.maintenance.partition.PartitionInspector;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.Table;

/**
 * Reads the {@code RANGE} expression partitions of an IBM Informix table from
 * its schema metadata ({@code sysfragments}).
 * <p>
 * Informix supports manual partition maintenance on
 * {@code FRAGMENT BY EXPRESSION} tables whose fragments are single-column
 * half-open range predicates on a {@code DATE} or {@code DATETIME YEAR TO ...}
 * column (plus an optional {@code REMAINDER} fragment). Informix
 * {@code FRAGMENT BY RANGE ... INTERVAL(...)} tables are managed automatically
 * by the database and are reported as {@code UNSUPPORTED}.
 * </p>
 */
public class InformixPartitionInspector implements PartitionInspector {

	/** Informix 11.70+ / 12.10+ / 14.10+ identifiers are limited to 128 bytes. */
	public static final int MAX_IDENTIFIER_BYTES = 128;

	@Override
	public List<PartitionPlanIssue> validateInitialization(Table table, PartitionPolicy policy,
			Collection<Table> tables) {
		List<PartitionPlanIssue> issues = new ArrayList<>();
		if (!table.getInherits().isEmpty()) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"Informix partition maintenance does not support typed subtables (UNDER)"));
		}
		if (table.getTableSpaceName() == null || table.getTableSpaceName().isBlank()) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.INITIALIZATION_BLOCKED, null, null,
					"Cannot determine target dbspace for Informix initialization on table: " + table.getName()));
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
		if (!parent.getInherits().isEmpty()) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"Informix partition maintenance does not support typed subtables (UNDER)"));
		}
		String strategy = partitioning.getSpecifics().get(InformixTableReader.INFORMIX_FRAGMENT_STRATEGY);
		if ("N".equalsIgnoreCase(strategy)) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"Informix RANGE/INTERVAL fragmented tables are managed by the database and not by partition maintenance"));
		}
		if (partitioning.getSubPartitioningType() != null || !partitioning.getSubPartitioningColumns().isEmpty()) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"Informix partition maintenance does not support composite partitioning"));
		}
		int remainderCount = 0;
		for (Partition partition : partitioning.getPartitions()) {
			if (InformixPartitionKeys.isRemainder(partition)) {
				remainderCount++;
			}
		}
		if (remainderCount > 1) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"Informix table has multiple REMAINDER fragments: " + parent.getName()));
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
		InformixPartitionKeys.Key key;
		try {
			key = InformixPartitionKeys.recognize(parent);
		} catch (PartitionKey.UnsupportedKeyException e) {
			key = null;
		}
		for (Partition partition : partitioning.getPartitions()) {
			String expr = partition.getSpecifics().get(InformixTableReader.INFORMIX_FRAGMENT_EXPRESSION);
			if (key == null) {
				result.add(new ExistingPartition(parent.getSchemaName(), partition.getName(),
						PartitionBound.unknown(expr)));
				continue;
			}
			PartitionBound bound = key.parseBound(expr);
			result.add(new ExistingPartition(parent.getSchemaName(), partition.getName(), bound,
					ExistingPartition.Kind.TABLE, false));
		}
		return result;
	}

	@Override
	public PartitionEnvironment observe(Connection connection) throws SQLException {
		DatabaseMetaData metaData = connection.getMetaData();
		return new PartitionEnvironment(metaData.getDatabaseProductName(), metaData.getDatabaseProductVersion(),
				IdentifierLimit.bytes(MAX_IDENTIFIER_BYTES, StandardCharsets.UTF_8));
	}
}
