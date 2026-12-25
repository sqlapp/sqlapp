/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.mysql.util.MySqlDefiner;

class OceanBaseMySqlDefinerTest {

	private static String normalize(final String raw) {
		Map<String, String> specifics = new HashMap<>();
		if (raw != null)
			specifics.put(MySqlDefiner.RAW_DEFINER, raw);
		OceanBaseMySqlDefiner.normalize(specifics);
		return specifics.get(MySqlDefiner.RAW_DEFINER);
	}

	@Test
	void unquotesRoutineDefiners() {
		// Observed in INFORMATION_SCHEMA.ROUTINES on OceanBase CE 4.3.5.6.
		assertEquals("root@%", normalize("'root'@'%'"));
		assertEquals("o'neil@10.0.0.%", normalize("'o''neil'@'10.0.0.%'"));
	}

	@Test
	void keepsMySqlFormAndAbsentDefiner() {
		assertEquals("root@%", normalize("root@%"));
		assertEquals("'root'@%", normalize("'root'@%"));
		assertNull(normalize(null));
	}
}
