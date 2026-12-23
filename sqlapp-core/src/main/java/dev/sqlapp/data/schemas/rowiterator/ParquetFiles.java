/* Copyright (C) 2026 Tatsuo Satoh */
package dev.sqlapp.data.schemas.rowiterator;

import java.io.EOFException;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Iterator;
import java.util.Map;

import dev.hardwood.InputFile;
import dev.hardwood.OutputFile;
import dev.hardwood.metadata.LogicalType;
import dev.hardwood.metadata.PhysicalType;
import dev.hardwood.metadata.RepetitionType;
import dev.hardwood.schema.FileSchema;
import dev.hardwood.schema.SchemaNode;
import dev.hardwood.schema.SchemaNode.PrimitiveNode;
import dev.hardwood.reader.ParquetFileReader;
import dev.hardwood.reader.RowReader;
import dev.hardwood.writer.Compression;
import dev.hardwood.writer.ParquetFileWriter;
import dev.hardwood.writer.StructBuilder;
import dev.hardwood.writer.WriterConfig;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Table;

/**
 * Typed, flat local Parquet files. Unsupported types fail before output
 * replacement.
 */
final class ParquetFiles {

	private ParquetFiles() {
	}

	static Iterable<Map<String, Object>> maps(final Path path) {
		return new dev.sqlapp.iterable.IndexedConvertIterable<Row, Map<String, Object>>(() -> {
			final Table table = new Table();
			table.setRowIteratorHandler(new ParquetRowIteratorHandler(path.toFile()));
			return table.getRows();
		}, (index, row) -> row.getValuesAsMap());
	}

	/**
	 * Writes one table with bounded row-group buffering and replaces output only on
	 * success.
	 */
	static long write(final Path output, final Table table) throws Exception {
		final Iterator<Row> rows = table.getRows().iterator();
		Path temporary = null;
		Throwable failure = null;
		boolean rowsClosed = false;
		try {
			// Typed readers initialize metadata before rows; text readers may need the
			// first row.
			boolean more = rows.hasNext();
			Row first = null;
			if (more && table.getColumns().isEmpty()) {
				first = rows.next();
				more = rows.hasNext();
			}
			final FileSchema schema = schema(table);
			final var columnTypes = table.getColumns().stream().map(Column::getDataType).toList();
			final Path target = output.toAbsolutePath();
			Files.createDirectories(target.getParent());
			temporary = Files.createTempFile(target.getParent(), ".parquet-", ".tmp");
			Files.delete(temporary);
			long count = 0;
			try (var writer = ParquetFileWriter.create(OutputFile.of(temporary), schema,
					WriterConfig.builder().compression(Compression.uncompressed())
							.rowGroupBufferTargetBytes(16L * 1024 * 1024).build())) {
				final var rowWriter = writer.rowWriter();
				if (first != null) {
					final Row initial = first;
					rowWriter.writeRow(record -> writeRow(record, initial, schema, table, columnTypes));
					count++;
				}
				while (more) {
					final Row row = rows.next();
					rowWriter.writeRow(record -> writeRow(record, row, schema, table, columnTypes));
					count++;
					more = rows.hasNext();
				}
			}
			rowsClosed = true;
			dev.sqlapp.util.iterator.IteratorCloseUtils.close(null, rows);
			try {
				Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (java.nio.file.AtomicMoveNotSupportedException e) {
				Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
			}
			return count;
		} catch (Exception | Error e) {
			failure = e;
			throw e;
		} finally {
			try {
				if (!rowsClosed)
					dev.sqlapp.util.iterator.IteratorCloseUtils.close(failure, rows);
			} catch (Exception e) {
				if (failure != null) {
					failure.addSuppressed(e);
				} else {
					failure = e;
					throw e;
				}
			} finally {
				if (temporary != null) {
					try {
						Files.deleteIfExists(temporary);
					} catch (IOException e) {
						if (failure != null)
							failure.addSuppressed(e);
						else
							throw e;
					}
				}
			}
		}
	}

	static FileSchema schema(final Table table) {
		if (table.getColumns().isEmpty())
			throw new IllegalArgumentException("Parquet requires typed columns; supply a Schema table.");
		final var builder = FileSchema.builder("sqlapp");
		for (Column c : table.getColumns())
			field(builder, c);
		return builder.build();
	}

	private static void field(final FileSchema.Builder schema, final Column c) {
		final DataType type = c.getDataType();
		if (type == null)
			throw unsupported(c, "column type is missing");
		PhysicalType physical;
		LogicalType logical = null;
		switch (type) {
		case BOOLEAN -> physical = PhysicalType.BOOLEAN;
		case TINYINT, SMALLINT, INT -> {
			physical = PhysicalType.INT32;
			logical = LogicalType.intType(type == DataType.TINYINT ? 8 : type == DataType.SMALLINT ? 16 : 32,
					true);
		}
		case BIGINT -> physical = PhysicalType.INT64;
		case REAL -> physical = PhysicalType.FLOAT;
		case FLOAT, DOUBLE -> physical = PhysicalType.DOUBLE;
		// BIT/VARBIT are bit strings such as "0101".
		case CHAR, VARCHAR, NCHAR, NVARCHAR, LONGVARCHAR, LONGNVARCHAR, CLOB, NCLOB, BIT, VARBIT -> {
			physical = PhysicalType.BYTE_ARRAY;
			logical = LogicalType.string();
		}
		case BINARY, VARBINARY, LONGVARBINARY, BLOB -> physical = PhysicalType.BYTE_ARRAY;
		case DECIMAL, NUMERIC -> {
			if (c.getLength() == null || c.getScale() == null || c.getLength() < 1 || c.getLength() > Integer.MAX_VALUE
					|| c.getScale() < 0 || c.getScale() > c.getLength())
				throw unsupported(c, "DECIMAL requires explicit positive precision and valid scale");
			physical = PhysicalType.BYTE_ARRAY;
			logical = LogicalType.decimal(c.getLength().intValue(), c.getScale());
		}
		case DATE -> {
			physical = PhysicalType.INT32;
			logical = LogicalType.date();
		}
		case TIME -> {
			physical = PhysicalType.INT64;
			logical = LogicalType.time(false, LogicalType.TimeUnit.NANOS);
		}
		case TIMESTAMP, DATETIME -> {
			physical = PhysicalType.INT64;
			logical = LogicalType.timestamp(false, LogicalType.TimeUnit.NANOS);
		}
		default -> throw unsupported(c, "unsupported type " + type);
		}
		if (logical == null)
			schema.primitive(c.getName(), physical, RepetitionType.OPTIONAL);
		else {
			final PhysicalType storage = physical;
			schema.primitive(c.getName(), logical, RepetitionType.OPTIONAL, field -> field.physicalType(storage));
		}
	}

	static IllegalArgumentException unsupported(Column c, String detail) {
		return new IllegalArgumentException("Parquet column '" + c.getName() + "': " + detail);
	}

	static ParquetFileReader reader(Path path) throws IOException {
		return ParquetFileReader.open(new ChannelInput(path));
	}

	/**
	 * Positional reads allow concurrent page decoding without a shared cursor.
	 * Hardwood's mapped input releases mappings only through GC, which can prevent
	 * replacing a closed input file on Windows. Buffers here own their bytes and
	 * closing the reader releases the channel deterministically.
	 */
	private static final class ChannelInput implements InputFile {
		private final Path path;
		private FileChannel channel;
		private long size;

		ChannelInput(Path path) {
			this.path = path;
		}

		@Override
		public void open() throws IOException {
			channel = FileChannel.open(path, StandardOpenOption.READ);
			size = channel.size();
		}

		@Override
		public ByteBuffer readRange(long offset, int length) throws IOException {
			if (offset < 0 || length < 0 || offset > size || length > size - offset)
				throw new IndexOutOfBoundsException("Parquet read range outside " + path);
			final ByteBuffer buffer = ByteBuffer.allocate(length);
			while (buffer.hasRemaining()) {
				if (channel.read(buffer, offset + buffer.position()) < 0)
					throw new EOFException("Truncated Parquet input: " + path);
			}
			return buffer.flip();
		}

		@Override
		public long length() {
			return size;
		}

		@Override
		public String name() {
			return path.toString();
		}

		@Override
		public void close() throws IOException {
			if (channel != null)
				channel.close();
		}
	}

	static Column column(SchemaNode field) {
		if (!(field instanceof PrimitiveNode) || field.repetitionType() == RepetitionType.REPEATED)
			throw new IllegalArgumentException("Unsupported nested/repeated Parquet column: " + field.name());
		PrimitiveNode p = (PrimitiveNode) field;
		var annotation = p.logicalType();
		Column c = new Column(field.name());
		if (annotation instanceof LogicalType.StringType)
			c.setDataType(DataType.VARCHAR);
		else if (annotation instanceof LogicalType.DecimalType d) {
			c.setDataType(DataType.DECIMAL);
			c.setLength(d.precision());
			c.setScale(d.scale());
		} else if (annotation instanceof LogicalType.DateType)
			c.setDataType(DataType.DATE);
		else if (annotation instanceof LogicalType.TimeType t) {
			if (t.isAdjustedToUTC())
				throw unsupported(c, "UTC-adjusted TIME is unsupported");
			c.setDataType(DataType.TIME);
		} else if (annotation instanceof LogicalType.TimestampType t) {
			if (t.isAdjustedToUTC())
				throw unsupported(c, "UTC-adjusted TIMESTAMP requires an explicit timezone policy");
			c.setDataType(DataType.TIMESTAMP);
		} else if (annotation instanceof LogicalType.IntType i) {
			if (!i.isSigned())
				throw unsupported(c, "unsigned integers are unsupported");
			c.setDataType(i.bitWidth() == 8 ? DataType.TINYINT
					: i.bitWidth() == 16 ? DataType.SMALLINT
							: i.bitWidth() == 32 ? DataType.INT : DataType.BIGINT);
		} else {
			if (annotation != null)
				throw unsupported(c, "unsupported logical type " + annotation);
			c.setDataType(switch (p.type()) {
			case BOOLEAN -> DataType.BOOLEAN;
			case INT32 -> DataType.INT;
			case INT64 -> DataType.BIGINT;
			case FLOAT -> DataType.REAL;
			case DOUBLE -> DataType.DOUBLE;
			case BYTE_ARRAY, FIXED_LEN_BYTE_ARRAY -> DataType.VARBINARY;
			default -> throw unsupported(c, "unsupported physical type " + p.type());
			});
		}
		return c;
	}

	static Object value(RowReader row, int index, FileSchema schema) {
		if (row.isNull(index))
			return null;
		var annotation = schema.getColumn(index).logicalType();
		if (annotation instanceof LogicalType.StringType)
			return row.getString(index);
		if (annotation instanceof LogicalType.DecimalType)
			return row.getDecimal(index);
		if (annotation instanceof LogicalType.DateType)
			return java.sql.Date.valueOf(row.getDate(index));
		if (annotation instanceof LogicalType.TimeType)
			return row.getTime(index);
		if (annotation instanceof LogicalType.TimestampType)
			return java.sql.Timestamp.valueOf(row.getLocalTimestamp(index));
		return row.getRawValue(index);
	}

	private static void writeRow(StructBuilder record, Row row, FileSchema schema, Table table,
			java.util.List<DataType> columnTypes) {
		if (table.getColumns().size() != schema.getColumnCount())
			throw new IllegalArgumentException(
					"Parquet input columns changed after the first row; supply a typed Schema XML file.");
		for (int i = 0; i < schema.getColumnCount(); i++) {
			Column c = table.getColumns().get(i);
			var field = schema.getColumn(i);
			if (!c.getName().equals(field.name()) || c.getDataType() != columnTypes.get(i))
				throw unsupported(c, "input type changed after the first row; supply a typed Schema XML file");
			Object v = row.get(c);
			if (v == null)
				continue;
			var annotation = field.logicalType();
			try {
				if (annotation instanceof LogicalType.StringType) {
					if (!(v instanceof CharSequence))
						throw unsupported(c, "expected text, received " + v.getClass().getName());
					record.setString(i, v.toString());
				} else if (annotation instanceof LogicalType.DecimalType d) {
					BigDecimal decimal = new BigDecimal(v.toString()).setScale(d.scale(),
							java.math.RoundingMode.UNNECESSARY);
					if (decimal.precision() > d.precision())
						throw unsupported(c, "decimal precision exceeded");
					record.setDecimal(i, decimal);
				} else if (annotation instanceof LogicalType.DateType) {
					LocalDate date = v instanceof java.sql.Date d ? d.toLocalDate() : (LocalDate) v;
					record.setInt(i, Math.toIntExact(date.toEpochDay()));
				} else if (annotation instanceof LogicalType.TimeType) {
					LocalTime time = v instanceof java.sql.Time t ? t.toLocalTime() : (LocalTime) v;
					if (time.getNano() != 0
							|| (v instanceof java.sql.Time t && Math.floorMod(t.getTime(), 1000) != 0))
						throw unsupported(c, "fractional TIME cannot be preserved by the Schema TIME model");
					record.setLong(i, time.toNanoOfDay());
				} else if (annotation instanceof LogicalType.TimestampType) {
					LocalDateTime t = v instanceof java.sql.Timestamp ts ? ts.toLocalDateTime() : (LocalDateTime) v;
					record.setLong(i, BigInteger.valueOf(t.toEpochSecond(ZoneOffset.UTC))
							.multiply(BigInteger.valueOf(1_000_000_000L)).add(BigInteger.valueOf(t.getNano())).longValueExact());
				} else
					switch (field.type()) {
					case BOOLEAN -> record.setBoolean(i, (Boolean) v);
					case INT32 -> record.setInt(i, new BigDecimal(v.toString()).intValueExact());
					case INT64 -> record.setLong(i, new BigDecimal(v.toString()).longValueExact());
					case FLOAT -> record.setFloat(i, ((Number) v).floatValue());
					case DOUBLE -> record.setDouble(i, ((Number) v).doubleValue());
					case BYTE_ARRAY -> record.setBinary(i, (byte[]) v);
					default -> throw unsupported(c, "unsupported physical type");
					}
			} catch (ArithmeticException | ClassCastException e) {
				throw new IllegalArgumentException("Parquet column '" + c.getName()
						+ "' cannot preserve the value as " + c.getDataType() + ".", e);
			}
		}
	}
}
