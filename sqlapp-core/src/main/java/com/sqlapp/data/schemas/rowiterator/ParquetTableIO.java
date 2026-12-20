/* Copyright (C) 2026 Tatsuo Satoh */
package com.sqlapp.data.schemas.rowiterator;

import java.nio.file.Path;
import java.util.Map;

import com.sqlapp.data.schemas.Table;

/**
 * Entry points for flat local Parquet files. The libraries are optional: they come
 * with the {@code sqlapp-parquet} artifact. This class must not use their types,
 * so that it can report that they are missing.
 */
public final class ParquetTableIO {

	private ParquetTableIO() {
	}

	/**
	 * Requires the libraries of the {@code sqlapp-parquet} artifact.
	 *
	 * @throws IllegalStateException when they are not on the class path
	 */
	public static void requireAvailable() {
		try {
			Class.forName("org.apache.parquet.hadoop.ParquetReader", false, ParquetTableIO.class.getClassLoader());
		} catch (final ClassNotFoundException | LinkageError e) {
			throw new IllegalStateException("Parquet needs optional libraries; add the dependency"
					+ " com.sqlapp:sqlapp-parquet with the same version as sqlapp-core", e);
		}
	}

	static Iterable<Map<String, Object>> maps(final Path path) {
		requireAvailable();
		return ParquetFiles.maps(path);
	}

	/**
	 * Writes one table with bounded row-group buffering and replaces output only on
	 * success.
	 *
	 * @throws IllegalStateException when the Parquet libraries are missing
	 */
	public static long write(final Path output, final Table table) throws Exception {
		requireAvailable();
		return ParquetFiles.write(output, table);
	}
}
