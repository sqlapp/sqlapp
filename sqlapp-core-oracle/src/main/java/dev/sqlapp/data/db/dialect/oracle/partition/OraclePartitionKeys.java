/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.partition;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * Recognizes supported Oracle single-column {@code RANGE} partition keys
 * ({@code DATE} and {@code TIMESTAMP}) and translates between Oracle
 * {@code HIGH_VALUE} expressions and typed partition bound values.
 */
public final class OraclePartitionKeys {

	private static final DateTimeFormatter ORACLE_DATE_FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss");
	private static final DateTimeFormatter ORACLE_TIMESTAMP_FORMAT = new DateTimeFormatterBuilder()
			.appendPattern("uuuu-MM-dd HH:mm:ss").optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
			.optionalEnd().toFormatter();

	private static final Pattern TO_DATE_PATTERN = Pattern
			.compile("(?i)^TO_DATE\\s*\\(\\s*'\\s*(\\d{4}-\\d{2}-\\d{2})(?:\\s+(\\d{2}:\\d{2}:\\d{2}))?\\s*'.*\\)$");
	private static final Pattern ANSI_DATE_PATTERN = Pattern.compile("(?i)^DATE\\s*'\\s*(\\d{4}-\\d{2}-\\d{2})\\s*'$");
	private static final Pattern TIMESTAMP_PATTERN = Pattern
			.compile("(?i)^TIMESTAMP\\s*'\\s*(\\d{4}-\\d{2}-\\d{2})[ T](\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?)\\s*'$");

	private OraclePartitionKeys() {
	}

	/** Recognized Oracle RANGE partition key. */
	public record Key(Column column, Kind kind) {

		public enum Kind {
			/**
			 * Oracle DATE column (mapped to {@link DataType#DATETIME} or
			 * {@link DataType#DATE}).
			 */
			DATE,
			/** Oracle TIMESTAMP (without time zone) column. */
			TIMESTAMP
		}

		/**
		 * Parses an Oracle {@code HIGH_VALUE} expression into a canonical ISO literal
		 * accepted by {@link dev.sqlapp.data.db.maintenance.partition.StrictPartitionValueParser}.
		 */
		public String toLiteral(String highValue) {
			if (highValue == null) {
				throw new IllegalArgumentException("Partition HIGH_VALUE is null");
			}
			String trimmed = highValue.trim();
			Matcher toDate = TO_DATE_PATTERN.matcher(trimmed);
			if (toDate.matches()) {
				String date = toDate.group(1);
				String time = toDate.group(2);
				if (column.getDataType() == DataType.DATE && (time == null || "00:00:00".equals(time))) {
					return date;
				}
				return date + "T" + (time == null ? "00:00:00" : time);
			}
			Matcher ansiDate = ANSI_DATE_PATTERN.matcher(trimmed);
			if (ansiDate.matches()) {
				String date = ansiDate.group(1);
				return column.getDataType() == DataType.DATE ? date : date + "T00:00:00";
			}
			Matcher ts = TIMESTAMP_PATTERN.matcher(trimmed);
			if (ts.matches()) {
				return ts.group(1) + "T" + ts.group(2);
			}
			throw new IllegalArgumentException("Unsupported Oracle partition HIGH_VALUE: " + highValue);
		}

		/**
		 * Formats a typed bound value into an Oracle {@code VALUES LESS THAN} SQL
		 * expression.
		 */
		public String toSql(Object value) {
			LocalDateTime ldt;
			if (value instanceof LocalDateTime dt) {
				ldt = dt;
			} else if (value instanceof LocalDate d) {
				ldt = d.atStartOfDay();
			} else {
				throw new IllegalArgumentException("Unsupported Oracle partition bound value: " + value);
			}
			if (kind == Kind.DATE) {
				if (ldt.getNano() != 0) {
					throw new IllegalArgumentException(
							"Oracle DATE partition bound cannot have fractional seconds: " + ldt);
				}
				return "TO_DATE('" + ORACLE_DATE_FORMAT.format(ldt)
						+ "', 'SYYYY-MM-DD HH24:MI:SS', 'NLS_CALENDAR=GREGORIAN')";
			}
			return "TIMESTAMP '" + ORACLE_TIMESTAMP_FORMAT.format(ldt) + "'";
		}
	}

	/**
	 * Resolves the initialization key for a non-partitioned column on Oracle 12.2+.
	 */
	public static Key forInitialization(Column column) {
		if (column == null) {
			return null;
		}
		DataType dataType = column.getDataType();
		if (dataType == DataType.DATE || dataType == DataType.DATETIME) {
			return new Key(column, Key.Kind.DATE);
		}
		if (dataType == DataType.TIMESTAMP) {
			return new Key(column, Key.Kind.TIMESTAMP);
		}
		return null;
	}

	/**
	 * Recognizes the RANGE partition key of an Oracle table.
	 *
	 * @param parent partitioned table
	 * @return recognized key
	 * @throws PartitionKey.UnsupportedKeyException when the key is not supported
	 */
	public static Key recognize(Table parent) {
		return recognize(parent, false);
	}

	/**
	 * Recognizes the RANGE partition key of an Oracle table, optionally allowing
	 * {@code HASH} subpartitioning when verified separately.
	 */
	public static Key recognize(Table parent, boolean allowHashSubpartition) {
		Partitioning partitioning = parent.getPartitioning();
		if (partitioning == null || partitioning.getPartitioningType() != PartitioningType.Range) {
			throw new PartitionKey.UnsupportedKeyException("Oracle partition maintenance requires RANGE partitioning");
		}
		if (partitioning.getSubPartitioningType() != null) {
			if (!allowHashSubpartition || partitioning.getSubPartitioningType() != PartitioningType.Hash) {
				throw new PartitionKey.UnsupportedKeyException(
						"Oracle partition maintenance does not support composite partitioning unless subpartitionBy (HASH) is configured");
			}
		}
		if (!CommonUtils.isEmpty(partitioning.getSpecifics().get("INTERVAL"))
				|| !CommonUtils.isEmpty(partitioning.getSpecifics().get("oracle.partition.interval"))) {
			throw new PartitionKey.UnsupportedKeyException(
					"Oracle interval-partitioned tables create partitions automatically and are not managed by partition maintenance");
		}
		if (partitioning.getPartitioningColumns().size() != 1) {
			throw new PartitionKey.UnsupportedKeyException(
					"Oracle partition maintenance requires a single-column RANGE partition key");
		}
		ReferenceColumn ref = partitioning.getPartitioningColumns().get(0);
		if (ref.isExpression()) {
			throw new PartitionKey.UnsupportedKeyException(
					"Oracle partition maintenance does not support expression partition keys");
		}
		Column column = parent.getColumns().get(ref.getName());
		if (column == null) {
			throw new PartitionKey.UnsupportedKeyException("Partition key column not found: " + ref.getName());
		}
		DataType dataType = column.getDataType();
		if (dataType == DataType.DATE || dataType == DataType.DATETIME) {
			return new Key(column, Key.Kind.DATE);
		}
		if (dataType == DataType.TIMESTAMP) {
			return new Key(column, Key.Kind.TIMESTAMP);
		}
		throw new PartitionKey.UnsupportedKeyException(
				"Oracle partition maintenance supports DATE and TIMESTAMP partition keys, not " + dataType);
	}
}
