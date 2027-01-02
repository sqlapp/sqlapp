/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.bulk;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.microsoft.sqlserver.jdbc.ISQLServerBulkData;
import com.microsoft.sqlserver.jdbc.SQLServerBulkCopyOptions;
import com.microsoft.sqlserver.jdbc.SQLServerException;
import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.sqlserver.SqlServerGeometryJdbcTypeHandler;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.BulkOption;
import dev.sqlapp.util.CommonUtils;

/** Streams a sqlapp Table's rows to the Microsoft JDBC bulk-copy API. */
public class BulkData implements ISQLServerBulkData, AutoCloseable {
	private static final java.util.regex.Pattern JSON_NUMBER = java.util.regex.Pattern
			.compile("-?(?:0|[1-9][0-9]*)(?:[.][0-9]+)?(?:[eE][+-]?[0-9]+)?");
	private final Table table;
	private final List<Column> columns = new ArrayList<>();
	private final Set<Integer> columnOrdinals = new LinkedHashSet<>();
	private final Iterator<Row> rows;
	private Row currentRow;
	private long rowCount;
	private boolean closed;

	public BulkData(final Table table, final BulkOption options) {
		this.table = java.util.Objects.requireNonNull(table, "table");
		final BulkOption effective = options == null ? BulkOption.defaults() : options;
		for (final Column column : table.getColumns()) {
			if (column.isHidden() || !CommonUtils.isEmpty(column.getFormula())
					|| (column.isIdentity() && !effective.isKeepIdentity())) {
				continue;
			}
			if (column.getDataType() == DataType.VECTOR && column.getSpecifics().get("vector_base_type") != null)
				throw new IllegalArgumentException(
						"Native SQL Server Bulk Copy supports FLOAT32 VECTOR only: " + column.getName());
			columns.add(column);
			columnOrdinals.add(columns.size());
		}
		this.rows = table.getRows().iterator();
	}

	public static SQLServerBulkCopyOptions toSqlServerOptions(final BulkOption options) throws SQLServerException {
		final BulkOption effective = options == null ? BulkOption.defaults() : options;
		final SQLServerBulkCopyOptions result = new SQLServerBulkCopyOptions();
		if (effective.getBatchSize() != null) {
			result.setBatchSize(effective.getBatchSize());
		}
		if (effective.getBulkCopyTimeout() != null) {
			result.setBulkCopyTimeout(effective.getBulkCopyTimeout());
		}
		result.setAllowEncryptedValueModifications(effective.isAllowEncryptedValueModifications());
		result.setCheckConstraints(effective.isCheckConstraints());
		result.setFireTriggers(effective.isFireTriggers());
		result.setKeepIdentity(effective.isKeepIdentity());
		result.setKeepNulls(effective.isKeepNulls());
		result.setTableLock(effective.isTableLock());
		result.setUseInternalTransaction(effective.isUseTransaction());
		return result;
	}

	@Override
	public Set<Integer> getColumnOrdinals() {
		return java.util.Collections.unmodifiableSet(columnOrdinals);
	}

	private Column getColumn(final int ordinal) {
		if (ordinal < 1 || ordinal > columns.size()) {
			throw new IllegalArgumentException("Invalid bulk column ordinal: " + ordinal);
		}
		return columns.get(ordinal - 1);
	}

	@Override
	public String getColumnName(final int ordinal) {
		return getColumn(ordinal).getName();
	}

	@Override
	public int getColumnType(final int ordinal) {
		final Column column = getColumn(ordinal);
		if (isGeometry(column)) {
			// geometry / geography are sent as the same serialized bytes that the regular
			// INSERT binds
			return java.sql.Types.VARBINARY;
		}
		if (column.getDataType() == DataType.VECTOR)
			return microsoft.sql.Types.VECTOR;
		if (column.getDataType() == null || column.getDataType().getJdbcType() == null) {
			return java.sql.Types.OTHER;
		}
		if (column.getDataType().getJdbcType() == java.sql.JDBCType.TIMESTAMP_WITH_TIMEZONE) {
			// The driver shifts the time when it is sent as the JDBC type.
			return microsoft.sql.Types.DATETIMEOFFSET;
		}
		if (column.getDataType() == DataType.BOOLEAN) {
			// BIT columns are BOOLEAN in the Schema model, which bulk copy does not accept.
			return java.sql.Types.BIT;
		}
		if (column.getDataType() == DataType.FLOAT) {
			// The value is a Double, which bulk copy does not accept as FLOAT.
			return java.sql.Types.DOUBLE;
		}
		if (column.getDataType() == DataType.UUID) {
			// Sent as text, which the server converts to UNIQUEIDENTIFIER.
			return java.sql.Types.CHAR;
		}
		return column.getDataType().getJdbcType().getVendorTypeNumber();
	}

	/**
	 * Length of the text in which the driver sends temporal values; a declared
	 * length of the column does not apply to it.
	 */
	private static final int TEMPORAL_TEXT_LENGTH = 50;
	private static final int UUID_TEXT_LENGTH = 36;
	/** SQL Server's widest decimal precision. */
	static final int MAX_DECIMAL_PRECISION = 38;
	/**
	 * Scale sent for a decimal without a declared precision: bulk copy rounds
	 * values to the scale it is given, and a transfer creates such columns as
	 * DECIMAL(38,19).
	 */
	static final int UNBOUNDED_DECIMAL_SCALE = 19;

	/**
	 * A decimal without a declared precision, such as PostgreSQL {@code numeric} or
	 * Oracle {@code NUMBER}. Bulk copy rejects precision 0 and rounds values to the
	 * scale it is given.
	 */
	private static boolean unboundedDecimal(final Column column) {
		return column.getDataType() == DataType.DECIMAL || column.getDataType() == DataType.NUMERIC;
	}

	@Override
	public int getPrecision(final int ordinal) {
		Column column = getColumn(ordinal);
		if (column.getDataType() == DataType.VECTOR) {
			Integer dimension = column.getVectorDimension();
			if (dimension == null || dimension < 1)
				throw new IllegalArgumentException("Missing VECTOR dimension for " + column.getName());
			return dimension;
		}
		if (column.getDataType() == DataType.UUID)
			return UUID_TEXT_LENGTH;
		switch (getColumnType(ordinal)) {
		case java.sql.Types.DATE, java.sql.Types.TIME, java.sql.Types.TIMESTAMP, microsoft.sql.Types.DATETIMEOFFSET:
			return TEMPORAL_TEXT_LENGTH;
		default:
			break;
		}
		final Long length = column.getLength();
		if (length == null && unboundedDecimal(column))
			return MAX_DECIMAL_PRECISION;
		return length == null ? 0 : Math.toIntExact(length);
	}

	@Override
	public int getScale(final int ordinal) {
		Column column = getColumn(ordinal);
		if (column.getDataType() == DataType.VECTOR)
			return 4;
		if (column.getLength() == null && unboundedDecimal(column))
			return UNBOUNDED_DECIMAL_SCALE;
		final Integer scale = column.getScale();
		return scale == null ? 0 : scale;
	}

	private static final java.time.format.DateTimeFormatter TIME_TEXT = java.time.format.DateTimeFormatter
			.ofPattern("HH:mm:ss.nnnnnnnnn", java.util.Locale.ROOT);

	@Override
	public Object[] getRowData() throws SQLException {
		if (currentRow == null) {
			throw new SQLException("next() must return true before getRowData()");
		}
		final Object[] values = new Object[columns.size()];
		for (int i = 0; i < columns.size(); i++) {
			final Column column = columns.get(i);
			final Object value = currentRow.get(column.getOrdinal());
			if (value != null && isGeometry(column)) {
				values[i] = SqlServerGeometryJdbcTypeHandler.toSqlServerBytes(
						Converters.standard().convertObject(value, org.geolatte.geom.Geometry.class));
			} else if (value != null && column.getDataType() == DataType.VECTOR) {
				values[i] = vectorValue(value, i + 1);
			} else if (value != null && getColumnType(i + 1) == java.sql.Types.TIMESTAMP) {
				values[i] = timestamp(value, column.getScale());
			} else if (value instanceof final java.time.OffsetDateTime time
					&& getColumnType(i + 1) == microsoft.sql.Types.DATETIMEOFFSET) {
				values[i] = microsoft.sql.DateTimeOffset.valueOf(time);
			} else if (value != null && column.getDataType() == DataType.UUID) {
				values[i] = value.toString();
			} else if (value instanceof final java.time.LocalDate date) {
				values[i] = java.time.format.DateTimeFormatter.ISO_LOCAL_DATE.format(date);
			} else if (value instanceof final java.time.LocalTime time) {
				// The driver parses the text, and LocalTime#toString() omits zero seconds.
				values[i] = TIME_TEXT.format(time);
			} else {
				values[i] = value;
			}
		}
		return values;
	}

	private static final java.time.format.DateTimeFormatter TIMESTAMP_TEXT = new java.time.format.DateTimeFormatterBuilder()
			.appendPattern("uuuu-MM-dd HH:mm:ss")
			.appendFraction(java.time.temporal.ChronoField.NANO_OF_SECOND, 0, 9, true)
			.toFormatter(java.util.Locale.ROOT);

	/**
	 * The driver sends the text of a date-time, so {@link java.util.Date} is not
	 * usable and {@link java.sql.Timestamp} can shift nonexistent DST times.
	 * Fraction digits that the column does not have are rounded away, as the server
	 * does for an INSERT; the legacy DATETIME rejects them in a text.
	 */
	static Object timestamp(final Object value, final Integer scale) {
		if (!(value instanceof java.util.Date) && !(value instanceof java.time.LocalDateTime)) {
			return value;
		}
		java.time.LocalDateTime time = value instanceof final java.time.LocalDateTime local ? local
				: value instanceof final java.sql.Timestamp timestamp ? timestamp.toLocalDateTime()
						: new java.sql.Timestamp(((java.util.Date) value).getTime()).toLocalDateTime();
		if (scale != null && scale >= 0 && scale < 9) {
			final long unit = Math.round(Math.pow(10, 9 - scale));
			time = time.withNano(0).plusNanos((time.getNano() + unit / 2) / unit * unit);
		}
		return TIMESTAMP_TEXT.format(time);
	}

	private microsoft.sql.Vector vectorValue(Object value, int ordinal) throws SQLException {
		Column column = getColumn(ordinal);
		int dimension = getPrecision(ordinal);
		int scale = getScale(ordinal);
		try {
			String text = value.toString().strip();
			if (!text.startsWith("[") || !text.endsWith("]"))
				throw new IllegalArgumentException("Expected a JSON array");
			String[] elements = text.substring(1, text.length() - 1).split(",", -1);
			if (elements.length != dimension)
				throw new IllegalArgumentException("Expected " + dimension + " vector elements");
			Float[] data = new Float[dimension];
			for (int i = 0; i < dimension; i++) {
				String element = elements[i].strip();
				if (!JSON_NUMBER.matcher(element).matches())
					throw new IllegalArgumentException("Expected a JSON number");
				data[i] = Float.valueOf(element);
				if (!Float.isFinite(data[i]))
					throw new IllegalArgumentException("Vector element is outside the finite range");
			}
			return new microsoft.sql.Vector(dimension, scale, data);
		} catch (IllegalArgumentException e) {
			throw new SQLException("Invalid VECTOR value for column " + column.getName(), e);
		}
	}

	@Override
	public boolean next() throws SQLException {
		try {
			if (!rows.hasNext()) {
				currentRow = null;
				close();
				return false;
			}
			currentRow = rows.next();
			rowCount++;
			return true;
		} catch (RuntimeException e) {
			throw new SQLException("Failed to read bulk row for " + table.getName(), e);
		}
	}

	private static boolean isGeometry(final Column column) {
		return column.getDataType() == DataType.GEOMETRY || column.getDataType() == DataType.GEOGRAPHY;
	}

	public long getRowCount() {
		return rowCount;
	}

	@Override
	public void close() throws SQLException {
		if (closed) {
			return;
		}
		closed = true;
		currentRow = null;
		if (rows instanceof AutoCloseable closeable) {
			try {
				closeable.close();
			} catch (Exception e) {
				throw new SQLException("Failed to close bulk row iterator", e);
			}
		}
	}
}
