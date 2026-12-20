/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package com.sqlapp.data.db.dialect.saphana.partition;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

import com.sqlapp.data.db.partition.ExistingPartition;
import com.sqlapp.data.db.partition.IdentifierLimit;
import com.sqlapp.data.db.partition.PartitionBound;
import com.sqlapp.data.db.partition.PartitionBoundValue;
import com.sqlapp.data.db.partition.PartitionEnvironment;
import com.sqlapp.data.db.partition.PartitionInspector;
import com.sqlapp.data.db.partition.PartitionKeyTypes;
import com.sqlapp.data.db.partition.PartitionPlanIssue;
import com.sqlapp.data.schemas.Column;
import com.sqlapp.data.schemas.Partition;
import com.sqlapp.data.schemas.Partitioning;
import com.sqlapp.data.schemas.ReferenceColumn;
import com.sqlapp.data.schemas.ReferenceColumnCollection;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.CommonUtils;

/**
 * Reads the {@code RANGE} partitions of an SAP HANA 2.0 column table from its
 * {@link Partitioning}. Each SAP HANA range partition carries explicit
 * half-open bounds ({@code low <= VALUES < high}) or {@code OTHERS} (default
 * partition).
 */
public class SapHanaPartitionInspector implements PartitionInspector {

	/** SAP HANA 2.0 identifiers are limited to 127 characters. */
	public static final int MAX_IDENTIFIER_CHARACTERS = 127;

	private static final DateTimeFormatter COMPACT_DATE = DateTimeFormatter.ofPattern("uuuuMMdd", Locale.ROOT)
			.withResolverStyle(ResolverStyle.STRICT);
	private static final DateTimeFormatter COMPACT_TIMESTAMP = DateTimeFormatter
			.ofPattern("uuuuMMddHHmmss", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
	private static final DateTimeFormatter ISO_DATE = DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT)
			.withResolverStyle(ResolverStyle.STRICT);
	private static final DateTimeFormatter ISO_TIMESTAMP = DateTimeFormatter
			.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);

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
		Class<?> keyClass = keyClassOf(parent);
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
			String low = normalizeBound(rawLow, keyClass);
			String high = normalizeBound(rawHigh, keyClass);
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

	private static Class<?> keyClassOf(Table parent) {
		Partitioning partitioning = parent.getPartitioning();
		if (partitioning == null) {
			return null;
		}
		ReferenceColumnCollection columns = partitioning.getPartitioningColumns();
		if (columns.size() != 1) {
			return null;
		}
		ReferenceColumn ref = columns.get(0);
		if (ref.isExpression() || ref.getName() == null) {
			return null;
		}
		Column column = parent.getColumns().get(ref.getName());
		return column == null ? null : PartitionKeyTypes.valueClassOf(column.getDataType());
	}

	private static String normalizeBound(String raw, Class<?> keyClass) {
		if (raw == null) {
			return null;
		}
		String trimmed = raw.trim();
		if (trimmed.isEmpty() || "*".equals(trimmed)) {
			return null;
		}
		String upper = trimmed.toUpperCase(Locale.ROOT);
		for (String prefix : new String[] { "TIMESTAMP ", "SECONDDATE ", "DATE " }) {
			if (upper.startsWith(prefix)) {
				trimmed = trimmed.substring(prefix.length()).trim();
				break;
			}
		}
		if (trimmed.length() >= 2 && trimmed.startsWith("'") && trimmed.endsWith("'")) {
			trimmed = trimmed.substring(1, trimmed.length() - 1).replace("''", "'").trim();
		}
		if (trimmed.isEmpty()) {
			return null;
		}
		if (trimmed.length() == 8 && isAllDigits(trimmed)) {
			try {
				LocalDate date = LocalDate.parse(trimmed, COMPACT_DATE);
				return keyClass == LocalDateTime.class ? ISO_DATE.format(date) + " 00:00:00" : ISO_DATE.format(date);
			} catch (DateTimeParseException ignored) {
				return trimmed;
			}
		}
		if (trimmed.length() == 10 && keyClass == LocalDateTime.class) {
			try {
				LocalDate date = LocalDate.parse(trimmed, ISO_DATE);
				return ISO_DATE.format(date) + " 00:00:00";
			} catch (DateTimeParseException ignored) {
				return trimmed;
			}
		}
		if (trimmed.length() == 14 && isAllDigits(trimmed)) {
			try {
				LocalDateTime dateTime = LocalDateTime.parse(trimmed, COMPACT_TIMESTAMP);
				if (keyClass == LocalDate.class && dateTime.toLocalTime().equals(LocalTime.MIDNIGHT)) {
					return ISO_DATE.format(dateTime.toLocalDate());
				}
				return ISO_TIMESTAMP.format(dateTime);
			} catch (DateTimeParseException ignored) {
				return trimmed;
			}
		}
		return trimmed;
	}

	private static boolean isAllDigits(String value) {
		for (int i = 0; i < value.length(); i++) {
			char ch = value.charAt(i);
			if (ch < '0' || ch > '9') {
				return false;
			}
		}
		return true;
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
