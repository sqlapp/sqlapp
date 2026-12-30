/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.partition;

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
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * Reads the {@code RANGE} partitions of an SAP HANA 2.0 column table from its
 * {@link Partitioning}. Each SAP HANA range partition carries explicit
 * half-open bounds ({@code low <= VALUES < high}) or {@code OTHERS} (default
 * partition).
 */
public class SapHanaPartitionInspector implements PartitionInspector {

	/** SAP HANA 2.0 identifiers are limited to 127 characters. */
	public static final int MAX_IDENTIFIER_CHARACTERS = 127;

	@Override
	public List<PartitionPlanIssue> validateInitialization(Table table, PartitionPolicy policy,
			Collection<Table> tables) {
		List<PartitionPlanIssue> issues = new ArrayList<>();
		if (table.getTableDataStoreType() != null && table.getTableDataStoreType().isRow()) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"SAP HANA partitioning requires a column table"));
		}
		issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.WARNING,
				PartitionPlanIssue.Code.INITIALIZATION_BLOCKED, null, null,
				"SAP HANA ALTER TABLE ... PARTITION BY auto-commits before executing, releasing any preceding table lock; ensure concurrent writers are stopped during initialization"));
		return issues;
	}

	@Override
	public List<PartitionPlanIssue> validateTable(Table parent, Collection<Table> tables) {
		List<PartitionPlanIssue> issues = new ArrayList<>();
		if ("DEFINITION".equals(parent.getSpecifics().get("PARTITIONING_REPRESENTATION"))) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"SAP HANA partition maintenance does not support three-level or definition-backed partitioning"));
			return issues;
		}
		if (parent.getTableDataStoreType() != null && parent.getTableDataStoreType().isRow()) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"SAP HANA partitioning requires a column table"));
			return issues;
		}
		Partitioning partitioning = parent.getPartitioning();
		if (partitioning == null) {
			return issues;
		}
		if (partitioning.getSubPartitioningType() != null) {
			issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
					PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
					"SAP HANA partition maintenance does not support multi-level (subpartitioned) tables"));
		}
		for (Partition partition : partitioning.getPartitions()) {
			if (isDynamicRange(partition)) {
				issues.add(new PartitionPlanIssue(PartitionPlanIssue.Severity.ERROR,
						PartitionPlanIssue.Code.UNSUPPORTED_OPERATION, null, null,
						"SAP HANA dynamic range partitioning is managed by the database and not by partition maintenance"));
				break;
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
		SapHanaPartitionKeys.Key key;
		try {
			key = SapHanaPartitionKeys.recognize(parent);
		} catch (PartitionKey.UnsupportedKeyException e) {
			key = null;
		}
		int index = 0;
		for (Partition partition : partitioning.getPartitions()) {
			index++;
			String name = partitionName(partition, index);
			String rawLow = partition.getLowValue();
			String rawHigh = partition.getHighValue();
			if (isOthers(rawLow, rawHigh)) {
				result.add(new ExistingPartition(parent.getSchemaName(), name, PartitionBound.defaultBound("OTHERS")));
				continue;
			}
			String low;
			String high;
			try {
				low = key != null ? key.toLiteral(rawLow) : SapHanaPartitionKeys.stripBoundDecorations(rawLow);
				high = key != null ? key.toLiteral(rawHigh) : SapHanaPartitionKeys.stripBoundDecorations(rawHigh);
			} catch (IllegalArgumentException e) {
				result.add(new ExistingPartition(parent.getSchemaName(), name,
						PartitionBound.unknown(formatExpression(rawLow, rawHigh))));
				continue;
			}
			if (low != null && low.equals(high)) {
				// Single-value partition (PARTITION VALUE = x), not a half-open range.
				result.add(
						new ExistingPartition(parent.getSchemaName(), name, PartitionBound.unknown("VALUE = " + low)));
				continue;
			}
			if ((low != null && !partition.isLowValueInclusive())
					|| (high != null && partition.isHighValueInclusive())) {
				result.add(new ExistingPartition(parent.getSchemaName(), name,
						PartitionBound.unknown(formatExpression(low, high))));
				continue;
			}
			PartitionBoundValue lower = low == null ? PartitionBoundValue.minValue() : PartitionBoundValue.of(low);
			PartitionBoundValue upper = high == null ? PartitionBoundValue.maxValue() : PartitionBoundValue.of(high);
			result.add(new ExistingPartition(parent.getSchemaName(), name,
					PartitionBound.range(List.of(lower), List.of(upper), formatExpression(low, high))));
		}
		return result;
	}

	@Override
	public PartitionEnvironment observe(Connection connection) throws SQLException {
		DatabaseMetaData metaData = connection.getMetaData();
		int maxChars = metaData.getMaxTableNameLength();
		if (maxChars <= 0) {
			maxChars = MAX_IDENTIFIER_CHARACTERS;
		}
		return new PartitionEnvironment(metaData.getDatabaseProductName(), metaData.getDatabaseProductVersion(),
				IdentifierLimit.characters(maxChars));
	}

	private static boolean isDynamicRange(Partition partition) {
		if ("TRUE".equalsIgnoreCase(partition.getSpecifics().get("IS_DYNAMIC"))) {
			return true;
		}
		if (!CommonUtils.isEmpty(partition.getSpecifics().get("DYNAMIC_RANGE_INTERVAL"))) {
			return true;
		}
		String threshold = partition.getStatistics().get("DYNAMIC_RANGE_THRESHOLD");
		if (threshold != null && !threshold.isBlank()) {
			try {
				if (Long.parseLong(threshold.trim()) > 0) {
					return true;
				}
			} catch (NumberFormatException ignored) {
			}
		}
		return false;
	}

	private static boolean isOthers(String rawLow, String rawHigh) {
		String low = rawLow == null ? null : rawLow.trim();
		String high = rawHigh == null ? null : rawHigh.trim();
		boolean lowEmpty = low == null || low.isEmpty() || "*".equals(low);
		boolean highEmpty = high == null || high.isEmpty() || "*".equals(high);
		return (lowEmpty && highEmpty) || "OTHERS".equalsIgnoreCase(low) || "OTHERS".equalsIgnoreCase(high);
	}

	private static String partitionName(Partition partition, int index) {
		if (!CommonUtils.isEmpty(partition.getName())) {
			return partition.getName();
		}
		if (!CommonUtils.isEmpty(partition.getId())) {
			return partition.getId();
		}
		return Integer.toString(index);
	}

	private static String formatExpression(String low, String high) {
		StringBuilder sb = new StringBuilder();
		if (low != null) {
			sb.append('\'').append(low).append("' <= ");
		}
		sb.append("VALUES");
		if (high != null) {
			sb.append(" < '").append(high).append('\'');
		}
		return sb.toString();
	}
}
