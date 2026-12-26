/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.sql;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Sequence;

class SequenceCacheSqlTest {
	@Test
	void preservesCacheSettingsAndRejectsInvalidSizes() {
		var registry = DialectResolver.getInstance().getDialect("Vertica", 25, 1).createSqlFactoryRegistry();
		var sequence = new Sequence("audit_seq");
		assertFalse(registry.createSql(sequence, SqlType.CREATE).get(0).getSqlText().contains("CACHE"));
		assertFalse(registry.createSql(sequence, SqlType.ALTER).get(0).getSqlText().contains("CACHE"));
		for (int none : new int[] { 0, 1 }) {
			sequence.setCacheSize(none);
			assertTrue(registry.createSql(sequence, SqlType.CREATE).get(0).getSqlText().contains("NO CACHE"));
			assertTrue(registry.createSql(sequence, SqlType.ALTER).get(0).getSqlText().contains("NO CACHE"));
		}
		sequence.setCacheSize(20);
		assertTrue(registry.createSql(sequence, SqlType.CREATE).get(0).getSqlText().contains("CACHE 20"));
		sequence.setCacheSize(-1);
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(sequence, SqlType.CREATE));
		assertThrows(IllegalArgumentException.class, () -> registry.createSql(sequence, SqlType.ALTER));
	}
}
