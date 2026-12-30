/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.partition;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Table;

/**
 * Recognizes Db2 LUW {@code RANGE} partition keys supported by partition
 * maintenance ({@code DATE} and {@code TIMESTAMP} single-column keys) and
 * converts between Db2 catalog bound strings and ISO literals / SQL literals.
 */
public final class Db2PartitionKeys {

	/**
	 * Matches Db2 canonical timestamp strings
	 * ({@code YYYY-MM-DD-HH.MM.SS[.ffffffffffff]}) as well as ISO timestamp strings
	 * ({@code YYYY-MM-DD[ |T]HH:MM:SS[.ffffffffffff]}).
	 */
	private static final Pattern TIMESTAMP_PATTERN = Pattern
			.compile("^(\\d{4}-\\d{2}-\\d{2})[- T](\\d{2})[.:](\\d{2})[.:](\\d{2})(?:\\.(\\d{1,12}))?$");

	private static final DateTimeFormatter DB2_TIMESTAMP = new DateTimeFormatterBuilder()
			.appendPattern("uuuu-MM-dd-HH.mm.ss").optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
			.optionalEnd().toFormatter();

	private Db2PartitionKeys() {
	}

	/**
	 * Recognized single-column key of a Db2 range-partitioned table.
	 *
	 * @param kind       supported key type
	 * @param columnName partition key column name
	 */
	public record Key(Kind kind, String columnName) {

		public enum Kind {
			DATE, TIMESTAMP
		}

		/**
		 * Converts a Db2 catalog bound value (from {@code SYSCAT.DATAPARTITIONS}) to an
		 * ISO literal accepted by
		 * {@link dev.sqlapp.data.db.maintenance.partition.StrictPartitionValueParser}.
		 *
		 * @param catalogValue raw {@code LOWVALUE} or {@code HIGHVALUE}
		 * @return ISO date or date-time literal
		 */
		public String toLiteral(String catalogValue) {
			if (catalogValue == null || catalogValue.isBlank()) {
				throw new IllegalArgumentException("Empty Db2 partition bound");
			}
			String raw = stripQuotes(catalogValue.trim());
			return switch (kind) {
			case DATE -> raw;
			case TIMESTAMP -> normalizeTimestamp(raw);
			};
		}

		/**
		 * Formats a typed bound value as a Db2 SQL literal.
		 *
		 * @param value {@link LocalDate} or {@link LocalDateTime}
		 * @return single-quoted Db2 SQL literal
		 */
		public String toSql(Object value) {
			if (value == null) {
				throw new IllegalArgumentException("Partition bound value is null");
			}
			return switch (kind) {
			case DATE -> {
				LocalDate date = value instanceof LocalDate d ? d
						: value instanceof LocalDateTime dt ? dt.toLocalDate() : null;
				if (date == null) {
					throw new IllegalArgumentException("Expected LocalDate for DATE key: " + value);
				}
				yield "'" + date + "'";
			}
			case TIMESTAMP -> {
				LocalDateTime dt = value instanceof LocalDateTime ldt ? ldt
						: value instanceof LocalDate d ? d.atStartOfDay() : null;
				if (dt == null) {
					throw new IllegalArgumentException("Expected LocalDateTime for TIMESTAMP key: " + value);
				}
				yield "'" + DB2_TIMESTAMP.format(dt) + "'";
			}
			};
		}
	}

	/**
	 * Resolves a single-column RANGE partition key for initializing a non-partitioned
	 * Db2 LUW table.
	 *
	 * @param table      ordinary table
	 * @param columnName partition key column name
	 * @return recognized key
	 * @throws PartitionKey.UnsupportedKeyException when the column is missing or
	 *                                              has an unsupported type
	 */
	public static Key forInitialization(Table table, String columnName) {
		if (table == null || columnName == null || columnName.isBlank()) {
			throw new PartitionKey.UnsupportedKeyException("partitionBy column is required");
		}
		Column column = table.getColumns().get(columnName);
		if (column == null) {
			throw new PartitionKey.UnsupportedKeyException("partition key column not found: " + columnName);
		}
		DataType type = column.getDataType();
		if (type == DataType.DATE) {
			return new Key(Key.Kind.DATE, column.getName());
		}
		if (type == DataType.TIMESTAMP || type == DataType.DATETIME) {
			return new Key(Key.Kind.TIMESTAMP, column.getName());
		}
		throw new PartitionKey.UnsupportedKeyException(
				"unsupported Db2 partition key type " + type + " on column " + column.getName());
	}

	/**
	 * Recognizes the partition key of {@code parent}.
	 *
	 * @param parent partitioned table
	 * @return recognized key
	 * @throws PartitionKey.UnsupportedKeyException when the table or key is not
	 *                                              supported
	 */
	public static Key recognize(Table parent) {
		Partitioning partitioning = parent == null ? null : parent.getPartitioning();
		if (partitioning == null) {
			throw new PartitionKey.UnsupportedKeyException("table is not partitioned");
		}
		if (partitioning.getPartitioningType() != PartitioningType.Range) {
			throw new PartitionKey.UnsupportedKeyException(
					"only RANGE partitioning is supported: " + partitioning.getPartitioningType());
		}
		if (partitioning.getSubPartitioningType() != null || !partitioning.getSubPartitioningColumns().isEmpty()) {
			throw new PartitionKey.UnsupportedKeyException("composite partitioning is not supported");
		}
		List<ReferenceColumn> keyCols = partitioning.getPartitioningColumns();
		if (keyCols.size() != 1) {
			throw new PartitionKey.UnsupportedKeyException(
					"partition maintenance requires a single key column (found " + keyCols.size() + ")");
		}
		ReferenceColumn ref = keyCols.get(0);
		if (!ref.getStatement().isEmpty()) {
			throw new PartitionKey.UnsupportedKeyException(
					"expression partition keys are not supported on Db2: " + ref.getStatement().getFirst());
		}
		Column column = parent.getColumns().get(ref.getName());
		if (column == null) {
			throw new PartitionKey.UnsupportedKeyException("partition key column not found: " + ref.getName());
		}
		DataType type = column.getDataType();
		if (type == DataType.DATE) {
			return new Key(Key.Kind.DATE, column.getName());
		}
		if (type == DataType.TIMESTAMP || type == DataType.DATETIME) {
			return new Key(Key.Kind.TIMESTAMP, column.getName());
		}
		throw new PartitionKey.UnsupportedKeyException(
				"unsupported Db2 partition key type " + type + " on column " + column.getName());
	}

	private static String stripQuotes(String value) {
		if (value.length() >= 2 && value.startsWith("'") && value.endsWith("'")) {
			return value.substring(1, value.length() - 1).replace("''", "'").trim();
		}
		return value;
	}

	private static String normalizeTimestamp(String raw) {
		Matcher m = TIMESTAMP_PATTERN.matcher(raw);
		if (!m.matches()) {
			throw new IllegalArgumentException("Unrecognized Db2 TIMESTAMP bound: " + raw);
		}
		String date = m.group(1);
		String hh = m.group(2);
		String mm = m.group(3);
		String ss = m.group(4);
		String frac = m.group(5);
		if (frac == null) {
			return date + " " + hh + ":" + mm + ":" + ss;
		}
		if (frac.length() > 9) {
			String extra = frac.substring(9);
			for (int i = 0; i < extra.length(); i++) {
				if (extra.charAt(i) != '0') {
					throw new IllegalArgumentException("Db2 TIMESTAMP bound has sub-nanosecond precision: " + raw);
				}
			}
			frac = frac.substring(0, 9);
		}
		return date + " " + hh + ":" + mm + ":" + ss + "." + frac;
	}
}
