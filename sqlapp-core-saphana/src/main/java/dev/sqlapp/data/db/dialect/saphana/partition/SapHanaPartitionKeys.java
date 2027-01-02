/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.partition;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.Year;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.maintenance.partition.PartitionInterval;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionKeyTypes;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Table;

/**
 * The RANGE keys of SAP HANA 2.0 that partition maintenance supports, and the
 * conversion of their bounds between SAP HANA catalog/DDL values and typed
 * dates/date-times:
 * <ul>
 * <li>{@code RANGE (col)} on a {@code DATE}, {@code SECONDDATE} or
 * {@code TIMESTAMP} column (date-granularity bounds {@code 'yyyy-MM-dd'} in DDL
 * and {@code yyyyMMdd} in {@code TABLE_PARTITIONS})</li>
 * <li>{@code RANGE (YEAR(col))} on a {@code DATE}, {@code SECONDDATE} or
 * {@code TIMESTAMP} column (bounds {@code yyyy})</li>
 * <li>{@code RANGE (MONTH(col))} on a {@code DATE}, {@code SECONDDATE} or
 * {@code TIMESTAMP} column (bounds {@code yyyyMM})</li>
 * <li>{@code RANGE (HOUR(col))} on a {@code SECONDDATE} or {@code TIMESTAMP}
 * column (bounds {@code 'yyyyMMddHH'})</li>
 * </ul>
 */
public final class SapHanaPartitionKeys {

	private static final Pattern FUNCTION = Pattern.compile(
			"(?is)^\\s*(YEAR|MONTH|HOUR)\\s*\\(\\s*(\"(?:[^\"]|\"\")+\"|[\\p{L}_][\\p{L}\\p{N}_$#]*)\\s*\\)\\s*$");

	private static final DateTimeFormatter COMPACT_DATE = DateTimeFormatter.ofPattern("uuuuMMdd", Locale.ROOT)
			.withResolverStyle(ResolverStyle.STRICT);
	private static final DateTimeFormatter COMPACT_MONTH = DateTimeFormatter.ofPattern("uuuuMM", Locale.ROOT)
			.withResolverStyle(ResolverStyle.STRICT);
	private static final DateTimeFormatter ISO_MONTH = DateTimeFormatter.ofPattern("uuuu-MM", Locale.ROOT)
			.withResolverStyle(ResolverStyle.STRICT);
	private static final DateTimeFormatter COMPACT_HOUR = DateTimeFormatter.ofPattern("uuuuMMddHH", Locale.ROOT)
			.withResolverStyle(ResolverStyle.STRICT);
	private static final DateTimeFormatter ISO_HOUR = DateTimeFormatter.ofPattern("uuuu-MM-dd HH", Locale.ROOT)
			.withResolverStyle(ResolverStyle.STRICT);
	private static final DateTimeFormatter COMPACT_TIMESTAMP = DateTimeFormatter
			.ofPattern("uuuuMMddHHmmss", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
	private static final DateTimeFormatter ISO_DATE = DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT)
			.withResolverStyle(ResolverStyle.STRICT);
	private static final DateTimeFormatter ISO_TIMESTAMP = DateTimeFormatter
			.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
	private static final DateTimeFormatter ISO_TIMESTAMP_FLEX = new DateTimeFormatterBuilder()
			.appendPattern("uuuu-MM-dd").optionalStart().appendLiteral(' ').optionalEnd().optionalStart()
			.appendLiteral('T').optionalEnd().appendPattern("HH:mm:ss").optionalStart()
			.appendFraction(ChronoField.NANO_OF_SECOND, 1, 9, true).optionalEnd().toFormatter(Locale.ROOT)
			.withResolverStyle(ResolverStyle.STRICT);

	/** A supported SAP HANA RANGE key shape. */
	public enum Function {
		/** {@code RANGE (col)}. */
		COLUMN,
		/** {@code RANGE (YEAR(col))}. */
		YEAR,
		/** {@code RANGE (MONTH(col))}. */
		MONTH,
		/** {@code RANGE (HOUR(col))}. */
		HOUR
	}

	/**
	 * A recognized SAP HANA partition key.
	 *
	 * @param function   the function, or {@link Function#COLUMN}
	 * @param column     the underlying key column
	 * @param valueClass value class of the bounds: {@link LocalDate} or
	 *                   {@link LocalDateTime}
	 * @param expression raw expression text, or {@code null} for a column key
	 */
	public record Key(Function function, Column column, Class<?> valueClass, String expression) {

		/**
		 * @return the key for {@code PartitionPlanner}
		 */
		public PartitionKey toPartitionKey() {
			if (function == Function.COLUMN) {
				return PartitionKey.column(column.getName(), valueClass);
			}
			PartitionInterval unit = switch (function) {
			case YEAR -> PartitionInterval.YEAR;
			case MONTH -> PartitionInterval.MONTH;
			case HOUR -> PartitionInterval.HOUR;
			default -> throw new IllegalStateException("Unexpected function: " + function);
			};
			String typeName = column.getDataTypeName() != null ? column.getDataTypeName()
					: (column.getDataType() == null ? null : column.getDataType().getTypeName());
			return PartitionKey.converted(column.getName(), typeName, valueClass,
					function.name().toLowerCase(Locale.ROOT) + "(" + column.getName() + ")", unit);
		}

		/**
		 * Formats a typed bound value for SAP HANA
		 * {@code ALTER TABLE ... ADD PARTITION}.
		 *
		 * @param value a {@link LocalDate} or {@link LocalDateTime}
		 * @return SQL bound literal
		 * @throws IllegalArgumentException when the value does not fit or align with
		 *                                  the key
		 */
		public String toSql(Object value) {
			LocalDateTime local = switch (value) {
			case LocalDate date -> date.atStartOfDay();
			case LocalDateTime dateTime -> dateTime;
			default -> throw new IllegalArgumentException("Unsupported SAP HANA partition bound value type: "
					+ (value == null ? "null" : value.getClass().getName()));
			};
			return switch (function) {
			case COLUMN -> {
				if (!local.toLocalTime().equals(LocalTime.MIDNIGHT)) {
					throw new IllegalArgumentException(
							"SAP HANA RANGE partition bounds must be date-aligned (00:00:00): " + local);
				}
				yield "'" + ISO_DATE.format(local.toLocalDate()) + "'";
			}
			case YEAR -> {
				if (local.getMonthValue() != 1 || local.getDayOfMonth() != 1
						|| !local.toLocalTime().equals(LocalTime.MIDNIGHT)) {
					throw new IllegalArgumentException(
							"SAP HANA YEAR() bounds must be aligned to Jan 1 00:00:00: " + value);
				}
				yield Integer.toString(local.getYear());
			}
			case MONTH -> {
				if (local.getDayOfMonth() != 1 || !local.toLocalTime().equals(LocalTime.MIDNIGHT)) {
					throw new IllegalArgumentException(
							"SAP HANA MONTH() bounds must be aligned to day 1 00:00:00: " + value);
				}
				yield COMPACT_MONTH.format(local.toLocalDate());
			}
			case HOUR -> {
				if (local.getMinute() != 0 || local.getSecond() != 0 || local.getNano() != 0) {
					throw new IllegalArgumentException(
							"SAP HANA HOUR() bounds must be aligned to the start of an hour: " + value);
				}
				yield "'" + COMPACT_HOUR.format(local) + "'";
			}
			};
		}

		/**
		 * Converts a raw bound value from SAP HANA {@code TABLE_PARTITIONS} into an ISO
		 * literal readable by {@code StrictPartitionValueParser}.
		 *
		 * @param raw raw catalog bound value (non-null, non-wildcard)
		 * @return normalized ISO literal
		 * @throws IllegalArgumentException when the bound cannot be parsed or is not
		 *                                  aligned
		 */
		public String toLiteral(String raw) {
			String trimmed = stripBoundDecorations(raw);
			if (trimmed == null) {
				return null;
			}
			return switch (function) {
			case COLUMN -> normalizeColumnBound(trimmed, valueClass);
			case YEAR -> normalizeYearBound(trimmed);
			case MONTH -> normalizeMonthBound(trimmed);
			case HOUR -> normalizeHourBound(trimmed);
			};
		}
	}

	private SapHanaPartitionKeys() {
	}

	/**
	 * Resolves a single-column RANGE partition key for initializing a non-partitioned
	 * SAP HANA column table.
	 *
	 * @param table      ordinary table
	 * @param columnName partition key column name
	 * @return the recognized column key
	 * @throws PartitionKey.UnsupportedKeyException when the column is missing or
	 *                                              has an unsupported type
	 */
	public static Key forInitialization(Table table, String columnName) {
		if (table == null || columnName == null || columnName.isBlank()) {
			throw new PartitionKey.UnsupportedKeyException("partitionBy column is required");
		}
		Column column = findColumn(table, unquote(columnName.trim()));
		Class<?> colClass = columnValueClass(column);
		if (colClass == null) {
			throw new PartitionKey.UnsupportedKeyException(
					"SAP HANA partition key must be a DATE, SECONDDATE or TIMESTAMP column: " + column.getName());
		}
		return new Key(Function.COLUMN, column, colClass, null);
	}

	/**
	 * Recognizes the partition key of an SAP HANA RANGE-partitioned table.
	 *
	 * @param table table with its columns and partitioning
	 * @return the recognized key
	 * @throws PartitionKey.UnsupportedKeyException when the key is not supported
	 */
	public static Key recognize(Table table) {
		return recognize(table, false);
	}

	/**
	 * Recognizes the partition key of an SAP HANA RANGE-partitioned table,
	 * optionally allowing {@code HASH} subpartitioning.
	 */
	public static Key recognize(Table table, boolean allowHashSubpartition) {
		Partitioning partitioning = table.getPartitioning();
		if (partitioning == null || partitioning.getPartitioningType() != PartitioningType.Range) {
			throw new PartitionKey.UnsupportedKeyException("the table is not partitioned by RANGE");
		}
		if (partitioning.getSubPartitioningType() != null) {
			if (!allowHashSubpartition || partitioning.getSubPartitioningType() != PartitioningType.Hash) {
				throw new PartitionKey.UnsupportedKeyException("the table has subpartitions");
			}
		}
		if (partitioning.getPartitioningColumns().size() != 1) {
			throw new PartitionKey.UnsupportedKeyException("the key must have exactly one element");
		}
		ReferenceColumn element = partitioning.getPartitioningColumns().get(0);
		String raw = element.isExpression() ? element.getExpression() : element.getName();
		if (raw == null || raw.isBlank()) {
			throw new PartitionKey.UnsupportedKeyException("the partition key is empty");
		}
		Matcher matcher = FUNCTION.matcher(raw);
		if (matcher.matches()) {
			if (table.getColumns().get(raw.trim()) != null) {
				throw new PartitionKey.UnsupportedKeyException("function-like column names are not supported: " + raw);
			}
			Function function = Function.valueOf(matcher.group(1).toUpperCase(Locale.ROOT));
			String columnName = unquote(matcher.group(2));
			Column column = findColumn(table, columnName);
			Class<?> colClass = columnValueClass(column);
			if (colClass == null) {
				throw new PartitionKey.UnsupportedKeyException(
						function + " requires a DATE, SECONDDATE or TIMESTAMP column: " + column.getName());
			}
			if (function == Function.HOUR && colClass != LocalDateTime.class) {
				throw new PartitionKey.UnsupportedKeyException(
						"HOUR() requires a SECONDDATE or TIMESTAMP column, not DATE: " + column.getName());
			}
			Class<?> valueClass = function == Function.HOUR ? LocalDateTime.class : LocalDate.class;
			return new Key(function, column, valueClass, raw.trim());
		}
		if (element.isExpression()) {
			throw new PartitionKey.UnsupportedKeyException("unsupported SAP HANA partition expression: " + raw);
		}
		String columnName = unquote(raw.trim());
		Column column = findColumn(table, columnName);
		Class<?> colClass = columnValueClass(column);
		if (colClass == null) {
			throw new PartitionKey.UnsupportedKeyException(
					"SAP HANA partition key must be a DATE, SECONDDATE or TIMESTAMP column: " + column.getName());
		}
		return new Key(Function.COLUMN, column, colClass, null);
	}

	/**
	 * @param element raw token from {@code LEVEL_1_EXPRESSION}
	 * @return {@code true} when {@code element} is an expression rather than a
	 *         plain or quoted column identifier
	 */
	public static boolean isExpressionToken(String element) {
		if (element == null) {
			return false;
		}
		String trimmed = element.trim();
		if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
			return false;
		}
		return trimmed.indexOf('(') >= 0;
	}

	/**
	 * Reads a normalized bound, or a bound of
	 * {@code PartitionApprovedPlan.canonical}, as the start of its period.
	 *
	 * @param literal {@code yyyy-MM-dd}, optionally followed by a time
	 * @return the date and time
	 */
	static LocalDateTime toDateTime(String literal) {
		return literal.length() == 10 ? LocalDate.parse(literal).atStartOfDay()
				: LocalDateTime.parse(literal.replace(' ', 'T'));
	}

	static String stripBoundDecorations(String raw) {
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
		return trimmed.isEmpty() ? null : trimmed;
	}

	static String normalizeColumnBound(String trimmed, Class<?> valueClass) {
		if (trimmed.length() == 8 && isAllDigits(trimmed)) {
			try {
				LocalDate date = LocalDate.parse(trimmed, COMPACT_DATE);
				return valueClass == LocalDateTime.class ? ISO_DATE.format(date) + " 00:00:00" : ISO_DATE.format(date);
			} catch (DateTimeParseException ignored) {
				return trimmed;
			}
		}
		if (trimmed.length() == 10 && valueClass == LocalDateTime.class) {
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
				if (valueClass == LocalDate.class && dateTime.toLocalTime().equals(LocalTime.MIDNIGHT)) {
					return ISO_DATE.format(dateTime.toLocalDate());
				}
				return ISO_TIMESTAMP.format(dateTime);
			} catch (DateTimeParseException ignored) {
				return trimmed;
			}
		}
		return trimmed;
	}

	private static String normalizeYearBound(String trimmed) {
		try {
			if (trimmed.length() == 4 && isAllDigits(trimmed)) {
				return ISO_DATE.format(Year.of(Integer.parseInt(trimmed)).atDay(1));
			}
			LocalDateTime dt = parseDateOrTimestamp(trimmed);
			if (dt != null) {
				if (dt.getMonthValue() != 1 || dt.getDayOfMonth() != 1
						|| !dt.toLocalTime().equals(LocalTime.MIDNIGHT)) {
					throw new IllegalArgumentException("SAP HANA YEAR() bound is not aligned to Jan 1: " + trimmed);
				}
				return ISO_DATE.format(dt.toLocalDate());
			}
		} catch (DateTimeParseException | NumberFormatException e) {
			throw new IllegalArgumentException("Invalid SAP HANA YEAR() bound: " + trimmed, e);
		}
		throw new IllegalArgumentException("Invalid SAP HANA YEAR() bound: " + trimmed);
	}

	private static String normalizeMonthBound(String trimmed) {
		try {
			if (trimmed.length() == 6 && isAllDigits(trimmed)) {
				return ISO_DATE.format(YearMonth.parse(trimmed, COMPACT_MONTH).atDay(1));
			}
			if (trimmed.length() == 7 && trimmed.charAt(4) == '-') {
				return ISO_DATE.format(YearMonth.parse(trimmed, ISO_MONTH).atDay(1));
			}
			LocalDateTime dt = parseDateOrTimestamp(trimmed);
			if (dt != null) {
				if (dt.getDayOfMonth() != 1 || !dt.toLocalTime().equals(LocalTime.MIDNIGHT)) {
					throw new IllegalArgumentException("SAP HANA MONTH() bound is not aligned to day 1: " + trimmed);
				}
				return ISO_DATE.format(dt.toLocalDate());
			}
		} catch (DateTimeParseException e) {
			throw new IllegalArgumentException("Invalid SAP HANA MONTH() bound: " + trimmed, e);
		}
		throw new IllegalArgumentException("Invalid SAP HANA MONTH() bound: " + trimmed);
	}

	private static String normalizeHourBound(String trimmed) {
		try {
			if (trimmed.length() == 10 && isAllDigits(trimmed)) {
				return ISO_TIMESTAMP.format(LocalDateTime.parse(trimmed, COMPACT_HOUR));
			}
			if (trimmed.length() == 13 && trimmed.charAt(4) == '-' && trimmed.charAt(7) == '-'
					&& (trimmed.charAt(10) == ' ' || trimmed.charAt(10) == 'T')) {
				String normalized = trimmed.charAt(10) == 'T' ? trimmed.substring(0, 10) + " " + trimmed.substring(11)
						: trimmed;
				return ISO_TIMESTAMP.format(LocalDateTime.parse(normalized, ISO_HOUR));
			}
			LocalDateTime dt = parseDateOrTimestamp(trimmed);
			if (dt != null) {
				if (dt.getMinute() != 0 || dt.getSecond() != 0 || dt.getNano() != 0) {
					throw new IllegalArgumentException(
							"SAP HANA HOUR() bound is not aligned to the start of an hour: " + trimmed);
				}
				return ISO_TIMESTAMP.format(dt);
			}
		} catch (DateTimeParseException e) {
			throw new IllegalArgumentException("Invalid SAP HANA HOUR() bound: " + trimmed, e);
		}
		throw new IllegalArgumentException("Invalid SAP HANA HOUR() bound: " + trimmed);
	}

	private static LocalDateTime parseDateOrTimestamp(String trimmed) {
		if (trimmed.length() == 8 && isAllDigits(trimmed)) {
			return LocalDate.parse(trimmed, COMPACT_DATE).atStartOfDay();
		}
		if (trimmed.length() == 10 && trimmed.charAt(4) == '-' && trimmed.charAt(7) == '-') {
			return LocalDate.parse(trimmed, ISO_DATE).atStartOfDay();
		}
		if (trimmed.length() == 14 && isAllDigits(trimmed)) {
			return LocalDateTime.parse(trimmed, COMPACT_TIMESTAMP);
		}
		if (trimmed.length() >= 19 && trimmed.charAt(4) == '-' && trimmed.charAt(7) == '-'
				&& (trimmed.charAt(10) == ' ' || trimmed.charAt(10) == 'T')) {
			return LocalDateTime.parse(trimmed, ISO_TIMESTAMP_FLEX);
		}
		return null;
	}

	private static Column findColumn(Table table, String name) {
		Column column = table.getColumns().get(name);
		if (column == null) {
			throw new PartitionKey.UnsupportedKeyException("the key column is not found: " + name);
		}
		return column;
	}

	private static Class<?> columnValueClass(Column column) {
		Class<?> byType = PartitionKeyTypes.valueClassOf(column.getDataType());
		if (byType == LocalDate.class || byType == LocalDateTime.class) {
			return byType;
		}
		String typeName = column.getDataTypeName();
		if (typeName == null) {
			return null;
		}
		return switch (typeName.trim().toUpperCase(Locale.ROOT)) {
		case "DATE" -> LocalDate.class;
		case "SECONDDATE", "TIMESTAMP" -> LocalDateTime.class;
		default -> null;
		};
	}

	private static String unquote(String value) {
		return value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")
				? value.substring(1, value.length() - 1).replace("\"\"", "\"")
				: value;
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
}
