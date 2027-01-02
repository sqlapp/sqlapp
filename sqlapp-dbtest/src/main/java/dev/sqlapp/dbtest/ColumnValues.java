/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.sql.Array;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLXML;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.DbDataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.db.datatype.PrecisionProperties;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Converts values for loading, and expected and actual values to one form in which
 * equal values are equal Java objects.
 */
final class ColumnValues {

	private static final JsonMapper JSON = JsonMapper.builder()
			.enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
			.enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN).build();

	private static final Pattern UUID_TEXT = Pattern
			.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");

	private enum Kind {
		NUMBER, FLOAT, DOUBLE, BOOLEAN, UUID, TEXT, FIXED_TEXT, DATE, TIME, TIMESTAMP, TIME_ZONED, TIMESTAMP_ZONED,
		JSON, BINARY, ARRAY, OTHER
	}

	private final Dialect dialect;
	private final Column column;
	private final Kind kind;
	private final boolean emptyIsNull;
	private final Integer digits;

	ColumnValues(final Dialect dialect, final Column column) {
		this.dialect = dialect;
		this.column = column;
		this.kind = isArray(column) ? Kind.ARRAY : kind(column);
		this.emptyIsNull = dialect.getDefaultExpressionSupport().emptyStringIsNull();
		this.digits = digits();
	}

	/** Some dialects, such as H2, keep an array only as a native type name. */
	private static boolean isArray(final Column column) {
		final String name = column.getDataTypeName();
		return column.getArrayDimension() > 0 || column.getDataType() == DataType.OTHER && name != null
				&& (name.toUpperCase(Locale.ROOT).matches(".*[ )]ARRAY(\\[\\d+])?") || name.endsWith("[]"));
	}

	private static Kind kind(final Column column) {
		final DataType type = column.getDataType();
		if (type == null) {
			return Kind.OTHER;
		}
		return switch (type) {
		case ARRAY -> Kind.ARRAY;
		case REAL -> Kind.FLOAT;
		case FLOAT -> column.getLength() != null && column.getLength() <= 24 ? Kind.FLOAT : Kind.DOUBLE;
		case DOUBLE -> Kind.DOUBLE;
		case BOOLEAN -> Kind.BOOLEAN;
		case BIT -> column.getLength() == null || column.getLength() <= 1 ? Kind.BOOLEAN : Kind.OTHER;
		case UUID -> Kind.UUID;
		case CHAR, NCHAR -> Kind.FIXED_TEXT;
		case DATE -> Kind.DATE;
		case TIME -> Kind.TIME;
		case SMALLDATETIME, DATETIME, TIMESTAMP -> Kind.TIMESTAMP;
		case TIME_WITH_TIMEZONE -> Kind.TIME_ZONED;
		case TIMESTAMP_WITH_TIMEZONE -> Kind.TIMESTAMP_ZONED;
		case ENUM, SET -> Kind.TEXT;
		case VARBIT, SQLXML -> Kind.OTHER;
		default -> type.isNumeric() ? Kind.NUMBER
				: type.isJson() ? Kind.JSON
						: type.isBinary() ? Kind.BINARY : type.isCharacter() ? Kind.TEXT : Kind.OTHER;
		};
	}

	/** Fractional second digits of the column, or null when they are unknown. */
	private Integer digits() {
		if (kind != Kind.TIME && kind != Kind.TIMESTAMP && kind != Kind.TIME_ZONED && kind != Kind.TIMESTAMP_ZONED) {
			return null;
		}
		final DbDataType<?> type = dialect.getDbDataType(column);
		Integer max = null;
		Integer standard = null;
		if (type instanceof final PrecisionProperties<?> precision) {
			max = precision.getMaxPrecision();
			standard = precision.getDefaultPrecision();
		}
		final Long declared = column.getLength() != null ? column.getLength()
				: standard == null ? null : Long.valueOf(standard);
		if (declared == null) {
			return null;
		}
		final long limited = max == null ? declared : Math.min(max, declared);
		return (int) Math.clamp(limited, 0, 9);
	}

	// ---- loading

	/** A value that the row of the Schema model and the bulk insert accept. */
	Object toLoad(final Object value) {
		if (value == null) {
			return null;
		}
		if (value instanceof ValueMatcher) {
			throw new IllegalArgumentException("a condition can be used only in expected data");
		}
		if (kind == Kind.ARRAY) {
			return list(value) instanceof final List<?> list ? list.toArray() : value;
		}
		if (value instanceof Map<?, ?> || value instanceof List<?>) {
			if (kind != Kind.JSON && kind != Kind.TEXT) {
				throw new IllegalArgumentException("a nested value needs a JSON, text or array column");
			}
			return JSON.writeValueAsString(value);
		}
		return switch (kind) {
		case NUMBER, FLOAT, DOUBLE -> value instanceof final Boolean bool ? (bool ? 1 : 0) : value;
		case BINARY -> bytes(value);
		case TEXT, FIXED_TEXT, JSON -> text(value);
		default -> local(value);
		};
	}

	/** CSV and Excel files hold an array as JSON text. */
	private static Object list(final Object value) {
		return value instanceof final String text && text.stripLeading().startsWith("[") ? parse(text) : value;
	}

	/** A column without a zone holds the local value of a time with a zone, in that zone. */
	private Object local(final Object value) {
		if (kind != Kind.DATE && kind != Kind.TIME && kind != Kind.TIMESTAMP) {
			return value;
		}
		return switch (value) {
		case final OffsetDateTime time -> time.toLocalDateTime();
		case final ZonedDateTime time -> time.toLocalDateTime();
		default -> value;
		};
	}

	private static String text(final Object value) {
		return value instanceof final BigDecimal decimal ? decimal.toPlainString() : String.valueOf(value);
	}

	private byte[] bytes(final Object value) {
		if (value instanceof final byte[] bytes) {
			return bytes;
		}
		if (value instanceof final UUID uuid) {
			return bytes(uuid);
		}
		final String text = String.valueOf(value);
		if (UUID_TEXT.matcher(text).matches()) {
			return bytes(UUID.fromString(text));
		}
		try {
			return Base64.getMimeDecoder().decode(text);
		} catch (final IllegalArgumentException e) {
			throw new IllegalArgumentException("a binary value must be Base64 or a UUID", e);
		}
	}

	private static byte[] bytes(final UUID uuid) {
		return ByteBuffer.allocate(16).putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits())
				.array();
	}

	// ---- comparing

	/** The comparable form of a value from a file. Fails when the column cannot hold it. */
	Object expected(final Object value) {
		if (value instanceof final ValueMatcher matcher) {
			return check(matcher);
		}
		if (value == null || emptyIsNull && "".equals(value)) {
			return null;
		}
		if (value instanceof Map<?, ?> || value instanceof List<?> && kind != Kind.ARRAY) {
			if (kind != Kind.JSON && kind != Kind.TEXT) {
				throw new IllegalArgumentException("a nested value needs a JSON, text or array column");
			}
			return new Json(json(value));
		}
		return switch (kind) {
		case NUMBER -> exactNumber(value);
		case FLOAT -> normalized(number(value).floatValue());
		case DOUBLE -> normalized(number(value).doubleValue());
		case DATE -> exactDate(value);
		case TIME, TIMESTAMP, TIME_ZONED, TIMESTAMP_ZONED -> temporal(value, true);
		case JSON -> new Json(json(parse(text(value))));
		case BINARY -> new Binary(HexFormat.of().formatHex(bytes(value)));
		case ARRAY -> array(list(value), true);
		default -> comparable(value);
		};
	}

	/**
	 * The comparable form of a value read with {@link #read}.
	 *
	 * @param expected the expected form, which decides whether a text is JSON
	 */
	Object actual(final Object value, final Object expected) {
		if (value == null) {
			return null;
		}
		if (kind == Kind.TEXT && expected instanceof Json) {
			try {
				return new Json(json(parse(text(value))));
			} catch (final IllegalArgumentException e) {
				return text(value);
			}
		}
		return switch (kind) {
		case NUMBER -> stripped(number(value));
		case FLOAT -> value instanceof final Number number ? normalized(number.floatValue())
				: normalized(number(value).floatValue());
		case DOUBLE -> value instanceof final Number number ? normalized(number.doubleValue())
				: normalized(number(value).doubleValue());
		case DATE, TIME, TIMESTAMP, TIME_ZONED, TIMESTAMP_ZONED -> temporal(value, false);
		case JSON -> new Json(json(
				parse(value instanceof final byte[] bytes ? new String(bytes, java.nio.charset.StandardCharsets.UTF_8)
						: text(value))));
		case BINARY -> new Binary(HexFormat.of().formatHex(value instanceof final byte[] bytes ? bytes : bytes(value)));
		case ARRAY -> array(value, false);
		default -> comparable(value);
		};
	}

	/** An expected form that accepts more than one value. */
	record Check(ValueMatcher matcher, Predicate<Object> test) {
		@Override
		public String toString() {
			return matcher.toString();
		}
	}

	/** Compares the results of {@link #expected} and {@link #actual}. */
	static boolean equal(final Object expected, final Object actual) {
		return expected instanceof final Check check ? check.test().test(actual) : Objects.equals(expected, actual);
	}

	private Check check(final ValueMatcher matcher) {
		return new Check(matcher, switch (matcher) {
		case ValueMatcher.NotNull notNull -> Objects::nonNull;
		case final ValueMatcher.Matches matches -> actual -> actual != null && matches.pattern()
				.matcher(actual instanceof final BigDecimal number ? number.toPlainString() : actual.toString()).matches();
		case final ValueMatcher.Near near -> near(near);
		case final ValueMatcher.Condition condition -> actual -> condition.test(plain(actual));
		});
	}

	private Predicate<Object> near(final ValueMatcher.Near near) {
		switch (kind) {
		case NUMBER, FLOAT, DOUBLE -> {
			final BigDecimal center = number(near.value());
			final BigDecimal tolerance = Matchers.number(near.tolerance());
			return actual -> actual != null && isFinite(actual)
					&& number(actual).subtract(center).abs().compareTo(tolerance) <= 0;
		}
		case DATE, TIME, TIMESTAMP, TIME_ZONED, TIMESTAMP_ZONED -> {
			final Temporal center = dayStart(temporal(near.value(), false));
			final Duration tolerance = Matchers.duration(near.tolerance());
			return actual -> actual != null
					&& Duration.between(center, dayStart(actual)).abs().compareTo(tolerance) <= 0;
		}
		default -> throw new IllegalArgumentException("near needs a number, date or time column");
		}
	}

	private static boolean isFinite(final Object value) {
		return !(value instanceof Float || value instanceof Double) || Double.isFinite(((Number) value).doubleValue());
	}

	private static Temporal dayStart(final Object value) {
		return value instanceof final LocalDate date ? date.atStartOfDay() : (Temporal) value;
	}

	/** What a condition sees instead of the internal forms. */
	private static Object plain(final Object actual) {
		return switch (actual) {
		case null -> null;
		case final Json json -> json.value();
		case final Binary binary -> HexFormat.of().parseHex(binary.hex());
		default -> actual;
		};
	}

	// ---- writing

	/** The value of a data set file for a value read with {@link #read}: one that JSON can hold. */
	Object toFile(final Object value) {
		final Object written = written(actual(value, null));
		return written instanceof final String text ? Expressions.literal(text) : written;
	}

	private static Object written(final Object value) {
		return switch (value) {
		case null -> null;
		case final Json json -> json.value() instanceof Map<?, ?> || json.value() instanceof List<?> ? json.value()
				: json.toString();
		case final Binary binary -> Base64.getEncoder().encodeToString(HexFormat.of().parseHex(binary.hex()));
		case final List<?> list -> {
			final List<Object> result = new ArrayList<>();
			list.forEach(element -> result.add(written(element)));
			yield result;
		}
		case final Number number -> {
			if (!isFinite(number)) {
				throw new IllegalArgumentException("a data set cannot hold this number");
			}
			yield number(number);
		}
		case final LocalTime time -> DateTimeFormatter.ISO_LOCAL_TIME.format(time);
		case final LocalDateTime time -> DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(time);
		case final OffsetTime time -> DateTimeFormatter.ISO_OFFSET_TIME.format(time);
		case final Instant time -> DateTimeFormatter.ISO_INSTANT.format(time);
		case final Boolean bool -> bool;
		default -> value.toString();
		};
	}

	/** Forms whose type differs from a plain text with the same content. */
	private record Json(Object value) {
		@Override
		public String toString() {
			return JSON.writeValueAsString(value);
		}
	}

	private record Binary(String hex) {
		@Override
		public String toString() {
			return "0x" + hex;
		}
	}

	private Object comparable(final Object value) {
		return switch (kind) {
		case BOOLEAN -> bool(value);
		case UUID -> uuid(value);
		case TEXT -> text(value);
		case FIXED_TEXT -> text(value).replaceFirst(" +$", "");
		default -> {
			Object converted = value;
			try {
				converted = column.getConverter().convertObject(value);
			} catch (final RuntimeException e) {
				// A type without a converter is compared as text.
			}
			yield converted instanceof final byte[] bytes ? new Binary(HexFormat.of().formatHex(bytes))
					: String.valueOf(converted);
		}
		};
	}

	private static Boolean bool(final Object value) {
		if (value instanceof final Boolean bool) {
			return bool;
		}
		if (value instanceof final byte[] bytes && bytes.length == 1) {
			return bytes[0] != 0;
		}
		return switch (String.valueOf(value).strip().toLowerCase(Locale.ROOT)) {
		case "true", "t", "1" -> true;
		case "false", "f", "0" -> false;
		default -> throw new IllegalArgumentException("not a boolean value");
		};
	}

	private static UUID uuid(final Object value) {
		if (value instanceof final UUID uuid) {
			return uuid;
		}
		if (value instanceof final byte[] bytes && bytes.length == 16) {
			final ByteBuffer buffer = ByteBuffer.wrap(bytes);
			return new UUID(buffer.getLong(), buffer.getLong());
		}
		final String text = String.valueOf(value).strip();
		if (!UUID_TEXT.matcher(text).matches()) {
			throw new IllegalArgumentException("not a UUID");
		}
		return UUID.fromString(text);
	}

	private static BigDecimal number(final Object value) {
		return switch (value) {
		case final BigDecimal decimal -> decimal;
		case final BigInteger integer -> new BigDecimal(integer);
		case final Boolean bool -> bool ? BigDecimal.ONE : BigDecimal.ZERO;
		default -> {
			try {
				yield new BigDecimal(String.valueOf(value).strip());
			} catch (final NumberFormatException e) {
				throw new IllegalArgumentException("not a number", e);
			}
		}
		};
	}

	private static BigDecimal stripped(final BigDecimal value) {
		return value.signum() == 0 ? BigDecimal.ZERO : value.stripTrailingZeros();
	}

	/** Zero has one form, like in SQL. */
	private static Float normalized(final float value) {
		return value == 0f ? 0f : value;
	}

	private static Double normalized(final double value) {
		return value == 0d ? 0d : value;
	}

	private BigDecimal exactNumber(final Object value) {
		final BigDecimal number = stripped(number(value));
		final Class<?> type = column.getDataType().getDefaultClass();
		final Integer scale = type != BigDecimal.class ? Integer.valueOf(0) : column.getScale();
		if (scale != null && number.scale() > scale) {
			throw new IllegalArgumentException(
					scale == 0 ? "the column holds only integers" : "the column holds only " + scale + " decimal places");
		}
		return number;
	}

	private Object exactDate(final Object source) {
		final Object value = local(source);
		if (!(value instanceof LocalDate)) {
			LocalDateTime time = null;
			try {
				time = Converters.standard().convertObject(value, LocalDateTime.class);
			} catch (final RuntimeException e) {
				// A plain date; converted below.
			}
			if (time != null && !time.toLocalTime().equals(LocalTime.MIDNIGHT)) {
				throw new IllegalArgumentException("the column holds only dates");
			}
		}
		return temporal(value, true);
	}

	private Object temporal(final Object source, final boolean round) {
		final Object value = local(source);
		final Converters converters = Converters.standard();
		final Object result = switch (kind) {
		case DATE -> converters.convertObject(value, LocalDate.class);
		case TIME -> {
			final LocalTime time = converters.convertObject(value, LocalTime.class);
			yield round ? time.plusNanos(rounding(time.getNano())) : time;
		}
		case TIMESTAMP -> {
			final LocalDateTime time = converters.convertObject(value, LocalDateTime.class);
			yield round ? time.plusNanos(rounding(time.getNano())) : time;
		}
		case TIME_ZONED -> {
			final OffsetTime time = converters.convertObject(value, OffsetTime.class);
			yield (round ? time.plusNanos(rounding(time.getNano())) : time).withOffsetSameInstant(ZoneOffset.UTC);
		}
		default -> {
			final OffsetDateTime time = converters.convertObject(value, OffsetDateTime.class);
			yield (round ? time.plusNanos(rounding(time.getNano())) : time).toInstant();
		}
		};
		if (result == null) {
			throw new IllegalArgumentException("not a date or time");
		}
		return result;
	}

	/** Nanoseconds to add so that the value has the digits of the column, half up. */
	private long rounding(final int nanos) {
		if (digits == null) {
			return 0;
		}
		long unit = 1;
		for (int i = digits; i < 9; i++) {
			unit *= 10;
		}
		return (nanos + unit / 2) / unit * unit - nanos;
	}

	private Object array(final Object value, final boolean expected) {
		final Object source;
		try {
			source = value instanceof final Array array ? array.getArray() : value;
		} catch (final SQLException e) {
			throw new IllegalArgumentException("cannot read the array", e);
		}
		final List<?> elements;
		if (source instanceof final List<?> list) {
			elements = list;
		} else if (source != null && source.getClass().isArray()) {
			final List<Object> list = new ArrayList<>();
			for (int i = 0; i < java.lang.reflect.Array.getLength(source); i++) {
				list.add(java.lang.reflect.Array.get(source, i));
			}
			elements = list;
		} else {
			return String.valueOf(source);
		}
		final ColumnValues units = column.getArrayDimension() > 0 ? elements() : null;
		final List<Object> result = new ArrayList<>();
		for (final Object element : elements) {
			if (element instanceof List<?> || element != null && element.getClass().isArray()
					&& !(element instanceof byte[])) {
				result.add(array(element, expected));
			} else if (units == null) {
				// The element type is unknown.
				result.add(element instanceof final Number number ? stripped(number(number))
						: element == null || element instanceof Boolean ? element : String.valueOf(element));
			} else {
				result.add(expected ? units.expected(element) : units.actual(element, null));
			}
		}
		return result;
	}

	private ColumnValues elements() {
		final Column unit = column.clone();
		unit.setArrayDimension(0);
		return new ColumnValues(dialect, unit);
	}

	static String jsonText(final Object value) {
		return JSON.writeValueAsString(value);
	}

	private static Object parse(final String text) {
		try {
			return JSON.readValue(text, Object.class);
		} catch (final JacksonException e) {
			throw new IllegalArgumentException("not valid JSON", e);
		}
	}

	/** Numbers are compared by value and object keys without order. */
	private static Object json(final Object value) {
		return switch (value) {
		case null -> null;
		case final Map<?, ?> map -> {
			final Map<String, Object> result = new LinkedHashMap<>();
			map.forEach((key, item) -> result.put(String.valueOf(key), json(item)));
			yield result;
		}
		case final List<?> list -> {
			final List<Object> result = new ArrayList<>();
			list.forEach(item -> result.add(json(item)));
			yield result;
		}
		case final Number number -> stripped(number(number));
		default -> value;
		};
	}

	// ---- reading

	/** Reads a column without the lenient conversions of the type handlers where they could hide a difference. */
	Object read(final ResultSet rows, final int index) throws SQLException {
		final Object value = switch (kind) {
		case NUMBER, FLOAT, DOUBLE, BOOLEAN, UUID, ARRAY -> rows.getObject(index);
		// The Oracle driver returns JSON as an object only with a connection property.
		case TEXT, FIXED_TEXT, JSON -> rows.getString(index);
		default -> {
			final DbDataType<?> type = column.getDataType() == null || column.getDataType().isDomain() ? null
					: dialect.getDbDataTypes().getDbType(column.getDataType());
			yield type == null || type.getJdbcTypeHandler() == null ? rows.getObject(index)
					: type.getJdbcTypeHandler().getObject(rows, index, column);
		}
		};
		// Large objects and arrays are valid only while the row is current.
		return switch (value) {
		case null -> null;
		case final Clob clob -> clob.getSubString(1, Math.toIntExact(clob.length()));
		case final Blob blob -> blob.getBytes(1, Math.toIntExact(blob.length()));
		case final SQLXML xml -> xml.getString();
		case final Array array -> array.getArray();
		default -> value;
		};
	}
}
