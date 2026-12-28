/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Sequence;

class TiDbSequenceCacheTest {
	private String create(final Integer cacheSize) {
		final Sequence sequence = new Sequence("s");
		sequence.setCacheSize(cacheSize);
		return new TiDb75().createSqlFactoryRegistry().createSql(sequence, SqlType.CREATE)
				.getFirst().getSqlText();
	}

	@Test
	void unspecifiedCacheUsesTheDatabaseDefault() {
		final String sql = create(null);
		assertFalse(sql.contains("CACHE"), sql);
	}

	@Test
	void explicitCacheRetainsItsMeaning() {
		for (final int size : List.of(0, 1)) {
			final String sql = create(size);
			assertTrue(sql.contains("NOCACHE"), sql);
		}
		for (final int size : List.of(2, 1000, Integer.MAX_VALUE)) {
			final String sql = create(size);
			assertTrue(sql.contains("CACHE " + size), sql);
			assertFalse(sql.contains("NOCACHE"), sql);
		}
		assertThrows(IllegalArgumentException.class, () -> create(-1));
	}
}
