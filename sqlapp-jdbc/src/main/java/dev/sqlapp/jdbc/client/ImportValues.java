/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.ParsePosition;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.time.temporal.TemporalAccessor;
import java.time.temporal.TemporalQuery;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import dev.sqlapp.config.SqlappConfig;
import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.PrecisionProperties;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Row;

/**
 * Normalizes the text of one column and converts it strictly: the shared
 * converters also accept texts such as {@code now} for a date or any number for
 * a boolean, which would hide mistakes in a file.
 */
final class ImportValues {

	/** A value that the column cannot take. The message leaves the value out. */
	static final class InvalidException extends Exception {
		private static final long serialVersionUID = 1L;
		private final ImportError.Code code;

		InvalidException(final ImportError.Code code, final String message) {
			super(message, null, false, false);
			this.code = code;
		}

		ImportError.Code code() {
			return code;
		}
	}

	private static final Pattern NUMBER = Pattern.compile("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d{1,4})?");

	private static final Map<String, Boolean> BOOLEANS = Map.of("true", true, "false", false, "1", true, "0", false,
			"t", true, "f", false, "yes", true, "no", false, "y", true, "n", false);

	private final Column column;
	private final InputSettings.ColumnRule rule;
	private final DateTimeFormatter dateFormat;
	private final DecimalFormat numberFormat;
	private final boolean emptyStringIsNull;
	/** Fraction digits that the column can have, or null when unknown. */
	private final Integer fractionDigits;

	ImportValues(final Column column, final InputSettings.ColumnRule rule, final Dialect dialect) {
		this(column, rule, dialect.getDefaultExpressionSupport().emptyStringIsNull(), fractionDigits(column, dialect));
	}

	ImportValues(final Column column, final InputSettings.ColumnRule rule, final boolean emptyStringIsNull) {
		this(column, rule, emptyStringIsNull, column.getScale());
	}

	private ImportValues(final Column column, final InputSettings.ColumnRule rule, final boolean emptyStringIsNull,
			final Integer fractionDigits) {
		this.fractionDigits = fractionDigits;
		this.column = column;
		this.rule = rule;
		this.emptyStringIsNull = emptyStringIsNull;
		this.dateFormat = rule == null || rule.dateFormat == null ? null
				: new DateTimeFormatterBuilder().appendPattern(rule.dateFormat)
						// yyyy is the year of an era, which a strict formatter must know.
						.parseDefaulting(ChronoField.ERA, 1).toFormatter(Locale.ROOT)
						.withResolverStyle(ResolverStyle.STRICT);
		this.numberFormat = rule == null || rule.numberFormat == null ? null : numberFormat(rule.numberFormat);
		final DataType dataType = column.getDataType();
		if (dateFormat != null && (dataType == null || !dataType.isDateTime())) {
			throw new IllegalArgumentException("dateFormat needs a date or time column: " + column.getName());
		}
		if (numberFormat != null && (dataType == null || !dataType.isNumeric() || dataType.isBoolean())) {
			throw new IllegalArgumentException("numberFormat needs a numeric column: " + column.getName());
		}
	}

	/** The database can have fewer digits than the Schema declares, as Informix. */
	private static Integer fractionDigits(final Column column, final Dialect dialect) {
		final Integer scale = column.getScale();
		if (column.getDataType() == null || !column.getDataType().isDateTime()) {
			return scale;
		}
		final var dbType = dialect.getDbDataTypes().getDbType(column.getDataType());
		Integer max = dbType instanceof final PrecisionProperties<?> type && type.getMaxPrecision() != null
				? type.getMaxPrecision().intValue() : null;
		if (dbType instanceof final dev.sqlapp.data.db.datatype.TimeType timeType && timeType.isUseSqlTime()) {
			// java.sql.Time drops digits below milliseconds when bound to the driver.
			max = max == null ? 3 : Math.min(max, 3);
		}
		if (max == null) {
			return scale;
		}
		return scale == null ? max : Math.min(scale, max);
	}

	static DecimalFormat numberFormat(final String pattern) {
		final DecimalFormat format = new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(Locale.ROOT));
		format.setParseBigDecimal(true);
		format.setStrict(true);
		return format;
	}

	/** Applies the requested normalization. */
	Object normalize(final Object value) {
		if (value instanceof EvaluatingImportReader.Value evaluated)
			return new EvaluatingImportReader.Value(normalize(evaluated.value()), evaluated.original());
		if (value instanceof ExcelReader.Cell cell) {
			return normalize(cell.value(column.getDataType()));
		}
		if (!(value instanceof String text) || rule == null) {
			return value;
		}
		if (rule.trim != null) {
			int start = 0;
			int end = text.length();
			while (rule.trim.left() && start < end && rule.trimCharacters.indexOf(text.charAt(start)) >= 0) {
				start++;
			}
			while (rule.trim.right() && start < end && rule.trimCharacters.indexOf(text.charAt(end - 1)) >= 0) {
				end--;
			}
			text = text.substring(start, end);
		}
		if (rule.replacements.containsKey(text)) {
			text = rule.replacements.get(text);
			if (text == null) {
				return null;
			}
		}
		if ((rule.emptyToNull || rule.blankToNull) && text.isEmpty()
				|| rule.blankToNull && text.chars().allMatch(c -> c == ' ') || rule.nullValues.contains(text)) {
			return null;
		}
		return text;
	}

	/** Whether the database stores the normalized value as NULL. */
	boolean isNull(final Object value) {
		if (value instanceof EvaluatingImportReader.Value evaluated)
			return isNull(evaluated.value());
		return value == null || emptyStringIsNull && "".equals(value) && isText();
	}

	private boolean isText() {
		return column.getDataType() == null || column.getDataType().isCharacter();
	}

	/**
	 * Converts a normalized value, sets it in the row, and returns the step-4
	 * value.
	 */
	Object putJava(final Row row, Object value) throws InvalidException {
		if (value instanceof EvaluatingImportReader.Failure failure)
			throw new InvalidException(ImportError.Code.INVALID_VALUE, failure.detail());
		if (value instanceof EvaluatingImportReader.Value)
			return put(row, value);
		final DataType type = column.getDataType();
		if (value != null && type != null) {
			if (type.isBinary()) {
				if (!(value instanceof byte[] bytes))
					throw invalid();
				if (column.getLength() != null && column.getLength() > 0 && bytes.length > column.getLength())
					throw outOfRange();
				value = bytes.clone();
			} else if (type.isNumeric() && !type.isBoolean() && value instanceof Number number) {
				try {
					value = number(number instanceof BigDecimal decimal ? decimal : new BigDecimal(number.toString()),
							type);
				} catch (final NumberFormatException e) {
					throw invalid();
				}
			} else if (type.isDateTime() && !(value instanceof String)) {
				if (value instanceof java.sql.Timestamp timestamp)
					value = timestamp.toLocalDateTime();
				else if (value instanceof java.sql.Time time)
					value = time.toLocalTime();
				else if (value instanceof java.sql.Date date)
					value = date.toLocalDate();
				if (!(value instanceof TemporalAccessor temporal))
					throw invalid();
				final Class<?> target = type.getDefaultClass();
				if (target == LocalDate.class && !(value instanceof LocalDate)
						|| target == LocalTime.class && !(value instanceof LocalTime)
						|| target == OffsetTime.class && !(value instanceof OffsetTime)
						|| target == OffsetDateTime.class && !(value instanceof OffsetDateTime)
						|| target == java.time.Instant.class && !(value instanceof java.time.Instant)
						|| target == LocalDateTime.class && !(value instanceof LocalDateTime))
					throw invalid();
				checkFraction(temporal);
			} else if (type.isBoolean() && !(value instanceof Boolean) && !(value instanceof String)) {
				throw invalid();
			} else if (type.isCharacter() && !(value instanceof String)) {
				throw invalid();
			}
		}
		return put(row, value);
	}

	/**
	 * Converts a normalized file value, sets it in the row, and returns the stored
	 * row value.
	 */
	Object put(final Row row, final Object value) throws InvalidException {
		if (value instanceof EvaluatingImportReader.Value evaluated)
			return evaluated.value() == null || evaluated.value() instanceof String
					? put(row, evaluated.value()) : putJava(row, evaluated.value());
		if (value == null) {
			row.put(column.getName(), null);
			return null;
		}
		final Object converted = convertValue(value);
		if (converted instanceof TemporalAccessor temporal)
			checkFraction(temporal);
		final Object stored;
		try {
			row.put(column.getName(), converted);
			stored = row.get(column.getName());
			validateStored(converted, stored);
		} catch (final RuntimeException e) {
			throw invalid();
		}
		return stored;
	}

	/** Checks the same conversion as put, without allocating or retaining a Row. */
	void validate(final Object value) throws InvalidException {
		final Object converted = convertValue(value);
		if (converted instanceof TemporalAccessor temporal)
			checkFraction(temporal);
		try {
			final Object stored = column.getConverter().convertObject(converted);
			if (value != null) {
				validateStored(converted, stored);
			}
		} catch (final RuntimeException e) {
			throw invalid();
		}
	}

	private void validateStored(final Object converted, final Object stored) throws InvalidException {
		if (stored == null) {
			throw invalid();
		}
		if ((converted instanceof LocalDateTime || converted instanceof LocalTime)
				&& !converted.equals(SqlappConfig.getDefault().getConverters().convertObject(stored, converted.getClass()))) {
			throw new InvalidException(ImportError.Code.OUT_OF_RANGE,
					"The time cannot be kept exactly as " + typeName());
		}
	}

	private Object convertValue(final Object value) throws InvalidException {
		if (value instanceof EvaluatingImportReader.Failure failure)
			throw new InvalidException(ImportError.Code.INVALID_VALUE, failure.detail());
		if (value instanceof String text)
			return convert(text);
		if (value instanceof BigDecimal decimal && column.getDataType() != null && column.getDataType().isNumeric()
				&& !column.getDataType().isBoolean()) {
			return number(decimal, column.getDataType());
		}
		return value;
	}

	private Object convert(final String text) throws InvalidException {
		final DataType type = column.getDataType();
		if (type == null || column.getArrayDimension() > 0) {
			return text;
		}
		if (type.isBinary()) {
			try {
				final byte[] bytes = java.util.Base64.getDecoder().decode(text);
				if (!java.util.Base64.getEncoder().encodeToString(bytes).equals(text)) {
					throw invalid();
				}
				if (column.getLength() != null && column.getLength() > 0 && bytes.length > column.getLength()) {
					throw outOfRange();
				}
				return bytes;
			} catch (final IllegalArgumentException e) {
				throw invalid();
			}
		}
		if (type.isBoolean()) {
			final Boolean value = BOOLEANS.get(text.toLowerCase(Locale.ROOT));
			if (value == null) {
				throw invalid();
			}
			return value;
		}
		if (type.isNumeric()) {
			return number(text, type);
		}
		if (type.isDateTime()) {
			return dateTime(text, type);
		}
		if (type.isCharacter() && column.getLength() != null && column.getLength() > 0
				&& text.codePointCount(0, text.length()) > column.getLength()) {
			throw new InvalidException(ImportError.Code.TOO_LONG, text.codePointCount(0, text.length())
					+ " characters for " + typeName() + "(" + column.getLength() + ")");
		}
		return text;
	}

	private Object number(final String text, final DataType type) throws InvalidException {
		final BigDecimal value;
		if (numberFormat != null) {
			final ParsePosition position = new ParsePosition(0);
			final Number number = numberFormat.parse(text, position);
			if (!(number instanceof final BigDecimal decimal) || position.getIndex() != text.length()) {
				throw invalid();
			}
			value = decimal;
		} else {
			if (!NUMBER.matcher(text).matches()) {
				throw invalid();
			}
			value = new BigDecimal(text);
		}
		return number(value, type);
	}

	private Object number(final BigDecimal value, final DataType type) throws InvalidException {
		final Class<?> javaType = type.getDefaultClass();
		if (javaType == Double.class || javaType == Float.class) {
			final double number = value.doubleValue();
			if (Double.isInfinite(number) || javaType == Float.class && Float.isInfinite((float) number)) {
				throw outOfRange();
			}
			return value;
		}
		// Zero fits every precision and scale, but BigDecimal counts it as one digit.
		final boolean zero = value.signum() == 0;
		final BigDecimal stripped = zero ? BigDecimal.ZERO : value.stripTrailingZeros();
		if (javaType == BigDecimal.class) {
			if (!zero && column.getLength() != null && column.getLength() > 0 && type != DataType.DECIMALFLOAT) {
				final int scale = column.getScale() == null ? 0 : column.getScale();
				if (stripped.scale() > scale || stripped.precision() - stripped.scale() > column.getLength() - scale) {
					throw outOfRange();
				}
			}
			return value;
		}
		if (stripped.scale() > 0) {
			throw outOfRange();
		}
		final BigInteger integer = stripped.toBigInteger();
		if (!fits(integer, javaType)) {
			throw outOfRange();
		}
		return integer;
	}

	private static boolean fits(final BigInteger value, final Class<?> type) {
		final int bits = type == Byte.class ? 8
				: type == Short.class ? 16 : type == Integer.class ? 32 : type == Long.class ? 64 : Integer.MAX_VALUE;
		return value.bitLength() < bits;
	}

	private Object dateTime(final String text, final DataType type) throws InvalidException {
		final Class<?> javaType = type.getDefaultClass();
		if (javaType == OffsetDateTime.class) {
			return parse(text, DateTimeFormatter.ISO_OFFSET_DATE_TIME, OffsetDateTime::from);
		}
		if (javaType == java.time.Instant.class) {
			return parse(text, DateTimeFormatter.ISO_OFFSET_DATE_TIME, java.time.Instant::from);
		}
		if (javaType == OffsetTime.class) {
			return parse(text, DateTimeFormatter.ISO_OFFSET_TIME, OffsetTime::from);
		}
		if (javaType == LocalTime.class) {
			return parse(text, DateTimeFormatter.ISO_LOCAL_TIME, LocalTime::from);
		}
		if (javaType == LocalDate.class) {
			return parse(text, DateTimeFormatter.ISO_LOCAL_DATE, LocalDate::from);
		}
		// A date alone is the start of the day, as Oracle DATE columns are often used.
		final boolean dateOnly = dateFormat == null && text.length() <= 10;
		return dateOnly ? parse(text, DateTimeFormatter.ISO_LOCAL_DATE, LocalDate::from).atStartOfDay()
				: parse(text, DateTimeFormatter.ISO_LOCAL_DATE_TIME, ImportValues::localDateTime);
	}

	/** Refuses fraction digits that the column would round away. */
	private <T extends TemporalAccessor> T checkFraction(final T value) throws InvalidException {
		final Integer scale = fractionDigits;
		if (scale != null && scale >= 0 && scale < 9 && value.isSupported(ChronoField.NANO_OF_SECOND)
				&& value.get(ChronoField.NANO_OF_SECOND) % Math.round(Math.pow(10, 9 - scale)) != 0) {
			throw new InvalidException(ImportError.Code.OUT_OF_RANGE,
					"More than " + scale + " fraction digits for " + typeName());
		}
		return value;
	}

	private static LocalDateTime localDateTime(final TemporalAccessor value) {
		final LocalTime time = value.query(java.time.temporal.TemporalQueries.localTime());
		return time == null ? LocalDate.from(value).atStartOfDay() : LocalDateTime.of(LocalDate.from(value), time);
	}

	private <T extends TemporalAccessor> T parse(final String text, final DateTimeFormatter iso,
			final TemporalQuery<T> query) throws InvalidException {
		try {
			if (dateFormat != null) {
				return checkFraction(dateFormat.parse(text, query));
			}
			final String standard = text.length() > 10 && text.charAt(10) == ' '
					? text.substring(0, 10) + 'T' + text.substring(11)
					: text;
			return checkFraction(iso.withResolverStyle(ResolverStyle.STRICT).parse(standard, query));
		} catch (final DateTimeException e) {
			throw invalid();
		}
	}

	private InvalidException invalid() {
		return new InvalidException(ImportError.Code.INVALID_VALUE,
				"Not a value of " + typeName() + (dateFormat != null ? " in the format " + rule.dateFormat
						: numberFormat != null ? " in the format " + rule.numberFormat : ""));
	}

	private InvalidException outOfRange() {
		final DataType type = column.getDataType();
		final boolean decimal = type.getDefaultClass() == BigDecimal.class && column.getLength() != null;
		return new InvalidException(ImportError.Code.OUT_OF_RANGE, "Does not fit " + typeName()
				+ (decimal ? "(" + column.getLength() + "," + (column.getScale() == null ? 0 : column.getScale()) + ")"
						: ""));
	}

	private String typeName() {
		return String.valueOf(column.getDataType());
	}
}
