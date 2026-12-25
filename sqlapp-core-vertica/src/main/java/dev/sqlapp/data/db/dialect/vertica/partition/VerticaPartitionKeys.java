/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.partition;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionBoundValue;
import dev.sqlapp.data.db.maintenance.partition.PartitionInterval;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/**
 * Recognizes normalized Vertica {@code PARTITION BY} expressions (verified on
 * Vertica 25.1.0) and parses {@code v_monitor.partitions.partition_key} values
 * into typed half-open {@link PartitionBound} ranges.
 */
public final class VerticaPartitionKeys {

	private static final Pattern DATE_TRUNC_PATTERN = Pattern
			.compile("^date_trunc\\s*\\(\\s*'([A-Za-z]+)'\\s*,\\s*(.+)\\s*\\)$", Pattern.CASE_INSENSITIVE);
	private static final Pattern DATE_PART_YEAR_PATTERN = Pattern
			.compile("^date_part\\s*\\(\\s*'year'\\s*,\\s*(.+)\\s*\\)$", Pattern.CASE_INSENSITIVE);
	private static final Pattern DATE_PART_MONTH_PATTERN = Pattern
			.compile("^date_part\\s*\\(\\s*'month'\\s*,\\s*(.+)\\s*\\)$", Pattern.CASE_INSENSITIVE);
	private static final Pattern CAST_DATE_PATTERN = Pattern.compile("^(.+?)\\s*::\\s*date$", Pattern.CASE_INSENSITIVE);
	private static final Pattern CAST_TIMESTAMP_PATTERN = Pattern
			.compile("^(.+?)\\s*::\\s*timestamp(?:\\s+without\\s+time\\s+zone)?$", Pattern.CASE_INSENSITIVE);
	private static final Pattern INT_CAST_SUFFIX = Pattern.compile("\\s*::\\s*(?:int|integer|bigint)$",
			Pattern.CASE_INSENSITIVE);
	private static final Pattern TIMEZONE_WRAP_PATTERN = Pattern
			.compile("^\"?timezone\"?\\s*\\(\\s*'([^']+)'\\s*,\\s*(.+)\\s*\\)$", Pattern.CASE_INSENSITIVE);

	private static final DateTimeFormatter YYYYMMDD = DateTimeFormatter.ofPattern("uuuuMMdd", Locale.ROOT);
	private static final DateTimeFormatter VERTICA_TS = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss", Locale.ROOT);
	private static final DateTimeFormatter ISO_DATE = DateTimeFormatter.ISO_LOCAL_DATE;

	private VerticaPartitionKeys() {
	}

	/** Expected format of {@code v_monitor.partitions.partition_key}. */
	public enum KeyFormat {
		TIMESTAMP, DATE, YYYYMM, YYYY
	}

	/** Resolved Vertica partition key with bound parsing metadata. */
	public record Resolved(PartitionKey key, KeyFormat format) {

		/**
		 * Parses one {@code partition_key} value into a typed half-open
		 * {@code [lower, upper)} bound.
		 *
		 * @throws IllegalArgumentException when the key is empty or cannot be parsed
		 */
		public PartitionBound parseBound(String partitionKey) {
			if (partitionKey == null || partitionKey.isBlank()) {
				throw new IllegalArgumentException("Empty Vertica partition_key (table may need REORGANIZE)");
			}
			String raw = partitionKey.trim();
			PartitionInterval unit = key.unit();
			try {
				if (format == KeyFormat.TIMESTAMP) {
					LocalDateTime start = parseTimestamp(raw);
					return buildTimestampBound(start, unit, raw);
				}
				LocalDate startDate = switch (format) {
				case DATE -> LocalDate.parse(raw, ISO_DATE);
				case YYYYMM -> {
					if (raw.length() != 6 || !raw.chars().allMatch(Character::isDigit)) {
						throw new IllegalArgumentException("Expected 6-digit YYYYMM partition_key: " + raw);
					}
					yield LocalDate.parse(raw + "01", YYYYMMDD);
				}
				case YYYY -> {
					if (raw.length() != 4 || !raw.chars().allMatch(Character::isDigit)) {
						throw new IllegalArgumentException("Expected 4-digit YYYY partition_key: " + raw);
					}
					yield LocalDate.of(Integer.parseInt(raw), 1, 1);
				}
				case TIMESTAMP -> throw new IllegalStateException();
				};
				LocalDate endDate = advanceDate(startDate, unit);
				if (key.valueClass() == LocalDate.class) {
					return PartitionBound.range(List.of(PartitionBoundValue.of(startDate.toString(), startDate)),
							List.of(PartitionBoundValue.of(endDate.toString(), endDate)), raw);
				}
				if (key.valueClass() == OffsetDateTime.class) {
					ZoneId zone = key.timeZone();
					OffsetDateTime lower = startDate.atStartOfDay(zone).toOffsetDateTime();
					OffsetDateTime upper = endDate.atStartOfDay(zone).toOffsetDateTime();
					return PartitionBound.range(List.of(PartitionBoundValue.of(lower.toString(), lower)),
							List.of(PartitionBoundValue.of(upper.toString(), upper)), raw);
				}
				LocalDateTime lower = startDate.atStartOfDay();
				LocalDateTime upper = endDate.atStartOfDay();
				return PartitionBound.range(List.of(PartitionBoundValue.of(lower.toString(), lower)),
						List.of(PartitionBoundValue.of(upper.toString(), upper)), raw);
			} catch (DateTimeParseException | NumberFormatException e) {
				throw new IllegalArgumentException(
						"Cannot parse Vertica partition_key '" + partitionKey + "': " + e.getMessage(), e);
			}
		}

		private PartitionBound buildTimestampBound(LocalDateTime start, PartitionInterval unit, String raw) {
			if (key.valueClass() == LocalDate.class) {
				LocalDate startDate = start.toLocalDate();
				LocalDate endDate = advanceDate(startDate, unit);
				return PartitionBound.range(List.of(PartitionBoundValue.of(startDate.toString(), startDate)),
						List.of(PartitionBoundValue.of(endDate.toString(), endDate)), raw);
			}
			if (key.valueClass() == OffsetDateTime.class) {
				ZoneId zone = key.timeZone();
				OffsetDateTime lower = start.atZone(zone).toOffsetDateTime();
				OffsetDateTime upper = unit.unit() == PartitionInterval.Unit.HOUR
						? OffsetDateTime.ofInstant(
								start.atZone(zone).withLaterOffsetAtOverlap().toInstant().plusSeconds(3600L), zone)
						: advanceDate(start.toLocalDate(), unit).atStartOfDay(zone).toOffsetDateTime();
				return PartitionBound.range(List.of(PartitionBoundValue.of(lower.toString(), lower)),
						List.of(PartitionBoundValue.of(upper.toString(), upper)), raw);
			}
			LocalDateTime upper = unit.unit() == PartitionInterval.Unit.HOUR ? start.plusHours(1)
					: advanceDate(start.toLocalDate(), unit).atStartOfDay();
			return PartitionBound.range(List.of(PartitionBoundValue.of(start.toString(), start)),
					List.of(PartitionBoundValue.of(upper.toString(), upper)), raw);
		}

		private static LocalDateTime parseTimestamp(String raw) {
			if (raw.length() == 10) {
				return LocalDate.parse(raw, ISO_DATE).atStartOfDay();
			}
			// Strip optional fractional seconds (e.g. .000000) if present
			String normalized = raw;
			int dot = normalized.indexOf('.');
			if (dot > 0) {
				normalized = normalized.substring(0, dot);
			}
			return LocalDateTime.parse(normalized, VERTICA_TS);
		}

		private static LocalDate advanceDate(LocalDate start, PartitionInterval unit) {
			return switch (unit.unit()) {
			case DAY -> start.plusDays(1);
			case MONTH -> start.plusMonths(1);
			case YEAR -> start.plusYears(1);
			default -> throw new IllegalArgumentException("Unexpected date unit: " + unit);
			};
		}
	}

	/**
	 * Recognizes the Vertica partition key of {@code table}.
	 *
	 * @throws PartitionKey.UnsupportedKeyException when the expression or column
	 *                                              type is not supported
	 */
	public static Resolved recognize(Table table) {
		String groupExpr = table.getSpecifics().get("PARTITION_GROUP_EXPRESSION");
		if (groupExpr != null && !groupExpr.isBlank()) {
			throw new PartitionKey.UnsupportedKeyException(
					"Vertica hierarchical partitioning (GROUP BY) is not supported: " + groupExpr);
		}
		String expr = table.getSpecifics().get("PARTITION_EXPRESSION");
		if (expr == null || expr.isBlank()) {
			throw new PartitionKey.UnsupportedKeyException("Table has no Vertica PARTITION BY expression");
		}
		String trimmed = stripOuterParens(expr.trim());
		PartitionInterval unit;
		KeyFormat format;
		String argExpr;

		Matcher truncMatcher = DATE_TRUNC_PATTERN.matcher(trimmed);
		String ymArg = parseYearMonthArg(trimmed, expr);
		String yearArg = ymArg == null ? parseYearOnlyArg(trimmed) : null;
		Matcher castDateMatcher = CAST_DATE_PATTERN.matcher(trimmed);

		if (truncMatcher.matches()) {
			String gran = truncMatcher.group(1).toLowerCase(Locale.ROOT);
			unit = switch (gran) {
			case "year" -> PartitionInterval.YEAR;
			case "month" -> PartitionInterval.MONTH;
			case "day" -> PartitionInterval.DAY;
			case "hour" -> PartitionInterval.HOUR;
			default -> throw new PartitionKey.UnsupportedKeyException(
					"Unsupported Vertica date_trunc granularity '" + gran + "' in: " + expr);
			};
			format = KeyFormat.TIMESTAMP;
			argExpr = truncMatcher.group(2).trim();
		} else if (ymArg != null) {
			unit = PartitionInterval.MONTH;
			format = KeyFormat.YYYYMM;
			argExpr = ymArg;
		} else if (yearArg != null) {
			unit = PartitionInterval.YEAR;
			format = KeyFormat.YYYY;
			argExpr = yearArg;
		} else if (castDateMatcher.matches()) {
			unit = PartitionInterval.DAY;
			format = KeyFormat.DATE;
			argExpr = castDateMatcher.group(1).trim();
		} else {
			// Bare column reference (DATE column)
			unit = PartitionInterval.DAY;
			format = KeyFormat.DATE;
			argExpr = trimmed;
		}

		// Check optional "timezone"('<zone>', <table>.<col>) wrapper
		String innerArg = stripOuterParens(argExpr);
		String explicitZone = null;
		Matcher tzMatcher = TIMEZONE_WRAP_PATTERN.matcher(innerArg);
		if (tzMatcher.matches()) {
			explicitZone = tzMatcher.group(1);
			innerArg = stripOuterParens(tzMatcher.group(2).trim());
		}

		// Vertica wraps DATE columns in (table.col)::timestamp inside date_part().
		// Only unwrap this cast when the referenced column is actually a DATE column.
		boolean hadTimestampCast = false;
		if (explicitZone == null) {
			Matcher tsCastMatcher = CAST_TIMESTAMP_PATTERN.matcher(innerArg);
			if (tsCastMatcher.matches()) {
				hadTimestampCast = true;
				innerArg = stripOuterParens(tsCastMatcher.group(1).trim());
			}
		}

		String columnName = extractColumnName(innerArg);
		if (columnName == null) {
			throw new PartitionKey.UnsupportedKeyException("Unrecognized Vertica partition expression: " + expr);
		}
		Column column = findColumn(table, columnName);
		if (column == null) {
			throw new PartitionKey.UnsupportedKeyException(
					"Partition key column not found on table " + table.getName() + ": " + columnName);
		}
		return resolveColumnType(expr, column, unit, format, explicitZone, hadTimestampCast);
	}

	private static String parseYearMonthArg(String trimmed, String originalExpr) {
		int plusIdx = findSingleTopLevelOperator(trimmed, '+');
		if (plusIdx < 0) {
			return null;
		}
		String leftSide = stripOuterParens(trimmed.substring(0, plusIdx).trim());
		String rightSide = stripIntCast(trimmed.substring(plusIdx + 1).trim());
		int mulIdx = findSingleTopLevelOperator(leftSide, '*');
		if (mulIdx < 0) {
			return null;
		}
		String leftFactor = stripIntCast(leftSide.substring(0, mulIdx).trim());
		String rightFactor = stripOuterParens(leftSide.substring(mulIdx + 1).trim());
		if (!"100".equals(rightFactor)) {
			return null;
		}
		Matcher yearMatcher = DATE_PART_YEAR_PATTERN.matcher(leftFactor);
		Matcher monthMatcher = DATE_PART_MONTH_PATTERN.matcher(rightSide);
		if (!yearMatcher.matches() || !monthMatcher.matches()) {
			return null;
		}
		String leftArg = stripOuterParens(yearMatcher.group(1).trim());
		String rightArg = stripOuterParens(monthMatcher.group(1).trim());
		if (!leftArg.equals(rightArg)) {
			throw new PartitionKey.UnsupportedKeyException(
					"Vertica year*100+month expression must reference the same column: " + originalExpr);
		}
		return leftArg;
	}

	private static String parseYearOnlyArg(String trimmed) {
		String stripped = stripIntCast(trimmed);
		Matcher m = DATE_PART_YEAR_PATTERN.matcher(stripped);
		return m.matches() ? m.group(1).trim() : null;
	}

	private static String stripIntCast(String expr) {
		String s = stripOuterParens(expr.trim());
		Matcher m = INT_CAST_SUFFIX.matcher(s);
		if (m.find()) {
			String before = s.substring(0, m.start()).trim();
			if (isBalanced(before)) {
				return stripOuterParens(before);
			}
		}
		return s;
	}

	private static int findSingleTopLevelOperator(String s, char op) {
		int found = -1;
		int depth = 0;
		boolean inSingle = false;
		boolean inDouble = false;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '\'' && !inDouble) {
				inSingle = !inSingle;
			} else if (c == '"' && !inSingle) {
				inDouble = !inDouble;
			} else if (!inSingle && !inDouble) {
				if (c == '(') {
					depth++;
				} else if (c == ')') {
					depth--;
				} else if (depth == 0 && c == op) {
					if (found >= 0) {
						return -1;
					}
					found = i;
				}
			}
		}
		return depth == 0 && !inSingle && !inDouble ? found : -1;
	}

	private static boolean isBalanced(String s) {
		int depth = 0;
		boolean inSingle = false;
		boolean inDouble = false;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '\'' && !inDouble) {
				inSingle = !inSingle;
			} else if (c == '"' && !inSingle) {
				inDouble = !inDouble;
			} else if (!inSingle && !inDouble) {
				if (c == '(') {
					depth++;
				} else if (c == ')') {
					depth--;
					if (depth < 0) {
						return false;
					}
				}
			}
		}
		return depth == 0 && !inSingle && !inDouble;
	}

	private static Resolved resolveColumnType(String expr, Column column, PartitionInterval unit, KeyFormat format,
			String explicitZone, boolean hadTimestampCast) {
		String nativeType = column.getDataTypeName() != null ? column.getDataTypeName().trim() : "";
		String lowerType = nativeType.toLowerCase(Locale.ROOT);
		boolean isDate = column.getDataType() == DataType.DATE || "date".equals(lowerType);
		boolean isTimestampTz = column.getDataType() == DataType.TIMESTAMP_WITH_TIMEZONE
				|| lowerType.startsWith("timestamptz") || lowerType.startsWith("timestamp with time zone");
		boolean isTimestamp = !isTimestampTz && (column.getDataType() == DataType.TIMESTAMP
				|| column.getDataType() == DataType.DATETIME || lowerType.startsWith("timestamp")
				|| lowerType.startsWith("datetime") || lowerType.startsWith("smalldatetime"));

		if (!isDate && !isTimestamp && !isTimestampTz) {
			throw new PartitionKey.UnsupportedKeyException(
					"Unsupported Vertica partition key column type '" + nativeType + "' on " + column.getName());
		}
		if (hadTimestampCast && !isDate) {
			throw new PartitionKey.UnsupportedKeyException("Timestamp cast is only supported on DATE columns: " + expr);
		}
		if (isDate) {
			if (explicitZone != null) {
				throw new PartitionKey.UnsupportedKeyException(
						"Time zone conversion is not supported on DATE column: " + expr);
			}
			if (unit.unit() == PartitionInterval.Unit.HOUR) {
				throw new PartitionKey.UnsupportedKeyException(
						"HOUR partitioning is not supported on DATE column: " + expr);
			}
			return new Resolved(PartitionKey.converted(column.getName(), nativeType.isEmpty() ? "date" : nativeType,
					LocalDate.class, expr, unit, null), format);
		}
		if (isTimestampTz) {
			if (explicitZone == null || explicitZone.isBlank()) {
				throw new PartitionKey.UnsupportedKeyException(
						"TIMESTAMPTZ partition key requires explicit timezone('zone', col) wrapper: " + expr);
			}
			ZoneId zone;
			try {
				zone = ZoneId.of(explicitZone);
			} catch (DateTimeException e) {
				throw new PartitionKey.UnsupportedKeyException(
						"Unknown time zone '" + explicitZone + "' in Vertica partition expression: " + expr);
			}
			return new Resolved(PartitionKey.converted(column.getName(),
					nativeType.isEmpty() ? "timestamptz" : nativeType, OffsetDateTime.class, expr, unit, zone), format);
		}
		// TIMESTAMP without time zone
		if (explicitZone != null) {
			throw new PartitionKey.UnsupportedKeyException(
					"Time zone wrapper is not supported on TIMESTAMP without time zone: " + expr);
		}
		return new Resolved(PartitionKey.converted(column.getName(), nativeType.isEmpty() ? "timestamp" : nativeType,
				LocalDateTime.class, expr, unit, null), format);
	}

	private static Column findColumn(Table table, String name) {
		Column exact = table.getColumns().get(name);
		if (exact != null) {
			return exact;
		}
		for (Column col : table.getColumns()) {
			if (col.getName() != null && col.getName().equalsIgnoreCase(name)) {
				return col;
			}
		}
		return null;
	}

	/**
	 * Extracts an unquoted column name from {@code col}, {@code "col"},
	 * {@code tbl.col}, or {@code "tbl"."col"}. Returns {@code null} if {@code ref}
	 * is not a simple column reference.
	 */
	static String extractColumnName(String ref) {
		if (ref == null || ref.isBlank()) {
			return null;
		}
		String s = stripOuterParens(ref.trim());
		// Split on top-level dot outside double quotes
		int dot = -1;
		boolean inQuote = false;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '"') {
				if (inQuote && i + 1 < s.length() && s.charAt(i + 1) == '"') {
					i++;
				} else {
					inQuote = !inQuote;
				}
			} else if (c == '.' && !inQuote) {
				if (dot >= 0) {
					return null; // more than 2 parts
				}
				dot = i;
			}
		}
		if (inQuote) {
			return null;
		}
		String colPart = (dot >= 0 ? s.substring(dot + 1) : s).trim();
		if (dot >= 0) {
			String tblPart = s.substring(0, dot).trim();
			if (!isValidIdentifier(tblPart)) {
				return null;
			}
		}
		if (!isValidIdentifier(colPart)) {
			return null;
		}
		return unquoteIdentifier(colPart);
	}

	private static boolean isValidIdentifier(String ident) {
		if (ident == null || ident.isEmpty()) {
			return false;
		}
		if (ident.startsWith("\"") && ident.endsWith("\"") && ident.length() >= 2) {
			for (int i = 1; i < ident.length() - 1; i++) {
				if (ident.charAt(i) == '"') {
					if (i + 1 < ident.length() - 1 && ident.charAt(i + 1) == '"') {
						i++;
					} else {
						return false;
					}
				}
			}
			return true;
		}
		if (!Character.isLetter(ident.charAt(0)) && ident.charAt(0) != '_') {
			return false;
		}
		for (int i = 1; i < ident.length(); i++) {
			char c = ident.charAt(i);
			if (!Character.isLetterOrDigit(c) && c != '_' && c != '$') {
				return false;
			}
		}
		return true;
	}

	private static String unquoteIdentifier(String ident) {
		if (ident.startsWith("\"") && ident.endsWith("\"") && ident.length() >= 2) {
			return ident.substring(1, ident.length() - 1).replace("\"\"", "\"");
		}
		return ident;
	}

	static String stripOuterParens(String s) {
		while (s.startsWith("(") && s.endsWith(")")) {
			int depth = 0;
			boolean wrapsAll = true;
			boolean inSingle = false;
			boolean inDouble = false;
			for (int i = 0; i < s.length(); i++) {
				char c = s.charAt(i);
				if (c == '\'' && !inDouble) {
					inSingle = !inSingle;
				} else if (c == '"' && !inSingle) {
					inDouble = !inDouble;
				} else if (!inSingle && !inDouble) {
					if (c == '(') {
						depth++;
					} else if (c == ')') {
						depth--;
						if (depth == 0 && i < s.length() - 1) {
							wrapsAll = false;
							break;
						}
					}
				}
			}
			if (!wrapsAll) {
				break;
			}
			s = s.substring(1, s.length() - 1).trim();
		}
		return s;
	}
}
