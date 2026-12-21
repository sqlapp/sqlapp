/* Copyright (C) 2026 Tatsuo Satoh */
package com.sqlapp.data.schemas.rowiterator;

import java.nio.file.Path;
import java.util.Map;

import com.sqlapp.data.schemas.Table;

/** Entry points for flat local Parquet files, backed by Hardwood in core. */
public final class ParquetTableIO {

	private ParquetTableIO() {
	}

	static Iterable<Map<String, Object>> maps(final Path path) {
		return ParquetFiles.maps(path);
	}

	/**
	 * Writes one table with bounded row-group buffering and replaces output only on
	 * success.
	 */
	public static long write(final Path output, final Table table) throws Exception {
		return ParquetFiles.write(output, table);
	}
}
