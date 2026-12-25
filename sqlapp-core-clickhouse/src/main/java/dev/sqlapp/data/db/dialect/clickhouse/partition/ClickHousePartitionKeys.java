/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.partition;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionBoundValue;
import dev.sqlapp.data.db.maintenance.partition.PartitionInterval;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/**
 * Recognizes ClickHouse {@code MergeTree} {@code PARTITION BY} expressions and
 * converts active partition identifiers into typed half-open
 * {@link PartitionBound} ranges.
 * <p>
 * Effective time zone precedence for {@code DateTime} / {@code DateTime64}
 * columns is strictly:
 * <ol>
 * <li>Explicit function argument (for example
 * {@code toYYYYMM(ts, 'Asia/Tokyo')})</li>
 * <li>Column type time zone (for example {@code DateTime('UTC')})</li>
 * <li>{@code serverTimeZone()} observed from the server</li>
 * </ol>
 * {@code Nullable(...)} and {@code Date32} partition key columns are rejected
 * in v1 because {@code system.parts} leaves {@code max_time} / {@code max_date}
 * unset (0 / {@code 1970-01-01}) for them.
 */
public final class ClickHousePartitionKeys {

	private static final Pattern FUNC_PATTERN = Pattern
			.compile("^([A-Za-z_][A-Za-z0-9_]*)\\s*\\(\\s*`?([A-Za-z_][A-Za-z0-9_]*)`?(?:\\s*,\\s*'([^']+)')?\\s*\\)$");
	private static final Pattern COL_ONLY_PATTERN = Pattern.compile("^`?([A-Za-z_][A-Za-z0-9_]*)`?$");
	private static final Pattern DATETIME_TZ_PATTERN = Pattern
			.compile("^DateTime(?:64)?\\s*\\((?:\\s*\\d+\\s*,)?\\s*'([^']+)'\\s*\\)$", Pattern.CASE_INSENSITIVE);
	private static final Pattern DATETIME_NO_TZ_PATTERN = Pattern.compile("^DateTime(?:64\\s*\\(\\s*\\d+\\s*\\))?$",
			Pattern.CASE_INSENSITIVE);

	private static final DateTimeFormatter YYYYMM = DateTimeFormatter.ofPattern("uuuuMM", Locale.ROOT);
	private static final DateTimeFormatter YYYYMMDD = DateTimeFormatter.ofPattern("uuuuMMdd", Locale.ROOT);
	private static final DateTimeFormatter ISO_DATE = DateTimeFormatter.ISO_LOCAL_DATE;

	private ClickHousePartitionKeys() {
	}

	/** Which {@code system.parts} column and format parses the partition start. */
	public enum ParseSource {
		PARTITION_ID_YYYYMM, PARTITION_ID_YYYYMMDD, PARTITION_ID_YYYY, PARTITION_ID_EPOCH_SECONDS, PARTITION_DATE
	}

	/** Resolved ClickHouse partition key with bound parsing metadata. */
	public record Resolved(PartitionKey key, ParseSource parseSource, boolean dateColumn) {

		/**
		 * Parses one active partition into a typed half-open {@code [lower, upper)}
		 * bound.
		 *
		 * @throws IllegalArgumentException when the partition value cannot be parsed
		 */
		public PartitionBound parseBound(String partitionId, String partitionDisplay) {
			if (partitionId == null || partitionId.isBlank()) {
				throw new IllegalArgumentException("Empty ClickHouse partition_id");
			}
			PartitionInterval unit = key.unit();
			if (parseSource == ParseSource.PARTITION_ID_EPOCH_SECONDS) {
				long epochSeconds;
				try {
					epochSeconds = Long.parseLong(partitionId.trim());
				} catch (NumberFormatException e) {
					throw new IllegalArgumentException(
							"Expected Unix epoch seconds in partition_id for " + key.function() + ": " + partitionId,
							e);
				}
				ZoneId zone = key.timeZone();
				Instant start = Instant.ofEpochSecond(epochSeconds);
				OffsetDateTime lower = OffsetDateTime.ofInstant(start, zone);
				OffsetDateTime upper = unit.unit() == PartitionInterval.Unit.DAY
						? LocalDate.ofInstant(start, zone).plusDays(1).atStartOfDay(zone).toOffsetDateTime()
						: OffsetDateTime.ofInstant(start.plusSeconds(3600L), zone);
				return PartitionBound.range(List.of(PartitionBoundValue.of(lower.toString(), lower)),
						List.of(PartitionBoundValue.of(upper.toString(), upper)), partitionId);
			}
			LocalDate startDate = parseStartDate(partitionId, partitionDisplay);
			LocalDate endDate = switch (unit.unit()) {
			case DAY -> startDate.plusDays(1);
			case MONTH -> startDate.plusMonths(1);
			case YEAR -> startDate.plusYears(1);
			default -> throw new IllegalArgumentException("Unexpected date unit: " + unit);
			};
			if (key.valueClass() == LocalDate.class) {
				return PartitionBound.range(List.of(PartitionBoundValue.of(startDate.toString(), startDate)),
						List.of(PartitionBoundValue.of(endDate.toString(), endDate)), partitionId);
			}
			ZoneId zone = key.timeZone();
			OffsetDateTime lower = startDate.atStartOfDay(zone).toOffsetDateTime();
			OffsetDateTime upper = endDate.atStartOfDay(zone).toOffsetDateTime();
			return PartitionBound.range(List.of(PartitionBoundValue.of(lower.toString(), lower)),
					List.of(PartitionBoundValue.of(upper.toString(), upper)), partitionId);
		}

		private LocalDate parseStartDate(String partitionId, String partitionDisplay) {
			try {
				return switch (parseSource) {
				case PARTITION_ID_YYYYMM -> {
					String s = partitionId.trim();
					if (s.length() != 6) {
						throw new IllegalArgumentException("Expected yyyyMM partition_id: " + s);
					}
					yield LocalDate.parse(s + "01", YYYYMMDD);
				}
				case PARTITION_ID_YYYYMMDD -> LocalDate.parse(partitionId.trim(), YYYYMMDD);
				case PARTITION_ID_YYYY -> {
					int year = Integer.parseInt(partitionId.trim());
					yield LocalDate.of(year, 1, 1);
				}
				case PARTITION_DATE -> {
					String raw = partitionDisplay != null && !partitionDisplay.isBlank() ? partitionDisplay.trim()
							: partitionId.trim();
					if (raw.startsWith("'") && raw.endsWith("'") && raw.length() >= 2) {
						raw = raw.substring(1, raw.length() - 1);
					}
					if (raw.length() == 8 && raw.chars().allMatch(Character::isDigit)) {
						yield LocalDate.parse(raw, YYYYMMDD);
					}
					yield LocalDate.parse(raw, ISO_DATE);
				}
				case PARTITION_ID_EPOCH_SECONDS -> throw new IllegalStateException();
				};
			} catch (DateTimeParseException | NumberFormatException e) {
				throw new IllegalArgumentException("Cannot parse ClickHouse partition bound (partition_id="
						+ partitionId + ", partition=" + partitionDisplay + "): " + e.getMessage(), e);
			}
		}
	}

	/**
	 * Recognizes the ClickHouse partition key of {@code table}.
	 *
	 * @param table          ClickHouse table with columns and specifics
	 * @param serverTimeZone effective {@code serverTimeZone()} observed from the
	 *                       server, or {@code null} when unknown
	 * @return resolved key
	 * @throws PartitionKey.UnsupportedKeyException when the key is not supported
	 */
	public static Resolved recognize(Table table, String serverTimeZone) {
		String expr = table.getSpecifics().get("clickhouse.partition_key");
		if (expr == null || expr.isBlank()) {
			expr = table.getSpecifics().get("clickhouse.partition_by");
		}
		if (expr == null || expr.isBlank()) {
			throw new PartitionKey.UnsupportedKeyException("Table has no ClickHouse PARTITION BY expression");
		}
		String trimmed = stripOuterParens(expr.trim());
		String functionName = null;
		String columnName;
		String functionZone = null;
		Matcher fm = FUNC_PATTERN.matcher(trimmed);
		if (fm.matches()) {
			functionName = fm.group(1);
			columnName = fm.group(2);
			functionZone = fm.group(3);
		} else {
			Matcher cm = COL_ONLY_PATTERN.matcher(trimmed);
			if (!cm.matches()) {
				throw new PartitionKey.UnsupportedKeyException("Unrecognized ClickHouse partition expression: " + expr);
			}
			columnName = cm.group(1);
		}
		Column column = table.getColumns().get(columnName);
		if (column == null) {
			throw new PartitionKey.UnsupportedKeyException(
					"Partition key column not found on table " + table.getName() + ": " + columnName);
		}
		String nativeType = column.getDataTypeName();
		if (nativeType == null || nativeType.isBlank()) {
			throw new PartitionKey.UnsupportedKeyException(
					"Native ClickHouse column type unavailable for " + columnName);
		}
		return recognize(trimmed, functionName, columnName, functionZone, nativeType.trim(), serverTimeZone);
	}

	/**
	 * Recognizes a ClickHouse partition key from its raw expression, column type,
	 * and server time zone.
	 */
	public static Resolved recognize(String expression, String functionName, String columnName, String functionZone,
			String nativeType, String serverTimeZone) {
		String lowerType = nativeType.toLowerCase(Locale.ROOT);
		if (lowerType.startsWith("nullable(") || lowerType.startsWith("lowcardinality(")) {
			throw new PartitionKey.UnsupportedKeyException(
					"Nullable or LowCardinality partition key columns are not supported in v1: " + nativeType);
		}
		if ("date32".equals(lowerType)) {
			throw new PartitionKey.UnsupportedKeyException(
					"Date32 partition key columns are not supported in v1 (system.parts max_date is unset)");
		}
		boolean isDate = "date".equals(lowerType);
		String columnZone = null;
		boolean isDateTime = false;
		if (!isDate) {
			Matcher tzMatcher = DATETIME_TZ_PATTERN.matcher(nativeType);
			if (tzMatcher.matches()) {
				isDateTime = true;
				columnZone = tzMatcher.group(1);
			} else if (DATETIME_NO_TZ_PATTERN.matcher(nativeType).matches()) {
				isDateTime = true;
			} else {
				throw new PartitionKey.UnsupportedKeyException(
						"Unsupported ClickHouse partition key column type: " + nativeType);
			}
		}
		PartitionInterval unit;
		ParseSource parseSource;
		if (functionName == null) {
			if (!isDate) {
				throw new PartitionKey.UnsupportedKeyException(
						"Bare column PARTITION BY is supported only for Date columns, not " + nativeType);
			}
			unit = PartitionInterval.DAY;
			parseSource = ParseSource.PARTITION_DATE;
		} else {
			switch (functionName) {
			case "toYYYYMM" -> {
				unit = PartitionInterval.MONTH;
				parseSource = ParseSource.PARTITION_ID_YYYYMM;
			}
			case "toStartOfMonth" -> {
				unit = PartitionInterval.MONTH;
				parseSource = ParseSource.PARTITION_DATE;
			}
			case "toYYYYMMDD" -> {
				unit = PartitionInterval.DAY;
				parseSource = ParseSource.PARTITION_ID_YYYYMMDD;
			}
			case "toDate" -> {
				unit = PartitionInterval.DAY;
				parseSource = ParseSource.PARTITION_DATE;
			}
			case "toStartOfDay" -> {
				if (!isDateTime) {
					throw new PartitionKey.UnsupportedKeyException(
							"toStartOfDay requires a DateTime column; use Date column directly or toDate(col)");
				}
				unit = PartitionInterval.DAY;
				parseSource = ParseSource.PARTITION_ID_EPOCH_SECONDS;
			}
			case "toYear" -> {
				unit = PartitionInterval.YEAR;
				parseSource = ParseSource.PARTITION_ID_YYYY;
			}
			case "toStartOfYear" -> {
				unit = PartitionInterval.YEAR;
				parseSource = ParseSource.PARTITION_DATE;
			}
			case "toStartOfHour" -> {
				if (!isDateTime) {
					throw new PartitionKey.UnsupportedKeyException("toStartOfHour requires a DateTime column");
				}
				unit = PartitionInterval.HOUR;
				parseSource = ParseSource.PARTITION_ID_EPOCH_SECONDS;
			}
			default -> throw new PartitionKey.UnsupportedKeyException(
					"Unsupported ClickHouse partition function: " + functionName);
			}
		}
		if (isDate) {
			if (functionZone != null) {
				throw new PartitionKey.UnsupportedKeyException(
						"Time zone argument is not supported on Date column: " + expression);
			}
			return new Resolved(PartitionKey.converted(columnName, nativeType, LocalDate.class, expression, unit, null),
					parseSource, true);
		}
		// Precedence: function argument -> column type -> serverTimeZone()
		String effectiveZoneId = functionZone != null ? functionZone
				: (columnZone != null ? columnZone : serverTimeZone);
		if (effectiveZoneId == null || effectiveZoneId.isBlank()) {
			throw new PartitionKey.UnsupportedKeyException(
					"Effective server time zone could not be determined for " + expression + " (" + nativeType + ")");
		}
		ZoneId zone;
		try {
			zone = ZoneId.of(effectiveZoneId);
		} catch (DateTimeException e) {
			throw new PartitionKey.UnsupportedKeyException(
					"Unknown ClickHouse time zone '" + effectiveZoneId + "' for " + expression);
		}
		return new Resolved(
				PartitionKey.converted(columnName, nativeType, OffsetDateTime.class, expression, unit, zone),
				parseSource, false);
	}

	private static String stripOuterParens(String s) {
		while (s.startsWith("(") && s.endsWith(")")) {
			int depth = 0;
			boolean wrapsAll = true;
			for (int i = 0; i < s.length(); i++) {
				char c = s.charAt(i);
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
			if (!wrapsAll) {
				break;
			}
			s = s.substring(1, s.length() - 1).trim();
		}
		return s;
	}
}
