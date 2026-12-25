/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.bulk.migration;

import java.util.List;

import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Row;

/** Converts a complete ordered key between row values and a durable token. */
public interface BulkMigrationKeysetCodec {
	/**
	 * Stable identity for settings that affect token encoding. Stateful codecs
	 * should override this and include those settings.
	 */
	default String getConfigurationFingerprint() {
		return getClass().getName();
	}

	String encode(List<Column> keyColumns, Row row);

	List<Object> decode(List<Column> keyColumns, String token);
}
