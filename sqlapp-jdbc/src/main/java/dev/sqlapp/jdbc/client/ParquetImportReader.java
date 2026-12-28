/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;

import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Row;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.rowiterator.ParquetRowIteratorHandler;
import dev.sqlapp.util.iterator.IteratorCloseUtils;

/**
 * Adapts the shared typed Parquet reader, retaining Schema validation and
 * cleanup.
 */
final class ParquetImportReader implements ImportReader {

	private final Table source = new Table();
	private final MessageDigest digest;
	private final Iterator<Row> rows;
	private boolean header;
	private boolean ended;
	private long row;
	private String fingerprint;

	ParquetImportReader(final Path path) {
		try {
			digest = MessageDigest.getInstance("SHA-256");
		} catch (final NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
		source.setRowIteratorHandler(new ParquetRowIteratorHandler(path.toFile()));
		rows = source.getRows().iterator();
	}

	@Override
	public Line read() throws IOException {
		if (ended)
			return null;
		try {
			if (!header) {
				rows.hasNext(); // Initializes the source Schema, also for an empty file.
				final List<Object> names = new ArrayList<>();
				for (final Column column : source.getColumns())
					names.add(column.getName());
				if (names.isEmpty())
					throw new MalformedException(1, "Parquet has no columns", null);
				header = true;
				return record(1, names);
			}
			if (!rows.hasNext()) {
				ended = true;
				fingerprint = HexFormat.of().formatHex(digest.digest());
				return null;
			}
			final Row data = rows.next();
			final List<Object> values = new ArrayList<>(source.getColumns().size());
			for (final Column column : source.getColumns())
				values.add(data.get(column));
			return record(++row, values);
		} catch (final RuntimeException e) {
			throw new MalformedException(Math.max(1, row + 1), "Invalid or unsupported Parquet schema or record", e);
		}
	}

	private Line record(final long number, final List<Object> values) {
		update(Long.toString(number).getBytes(StandardCharsets.UTF_8));
		update(Integer.toString(values.size()).getBytes(StandardCharsets.UTF_8));
		for (final Object value : values) {
			if (value == null) {
				update(null);
				continue;
			}
			update(value.getClass().getName().getBytes(StandardCharsets.UTF_8));
			update(value instanceof byte[] bytes ? bytes : value.toString().getBytes(StandardCharsets.UTF_8));
		}
		return new Line(number, values);
	}

	private void update(final byte[] bytes) {
		final int length = bytes == null ? -1 : bytes.length;
		for (int shift = 24; shift >= 0; shift -= 8)
			digest.update((byte) (length >>> shift));
		if (bytes != null)
			digest.update(bytes);
	}

	@Override
	public String fingerprint() {
		if (!ended)
			throw new IllegalStateException("Read all records first");
		return fingerprint;
	}

	@Override
	public void close() throws IOException {
		try {
			IteratorCloseUtils.close(null, rows);
		} catch (final RuntimeException e) {
			throw new IOException("Cannot close Parquet input", e);
		}
	}
}
