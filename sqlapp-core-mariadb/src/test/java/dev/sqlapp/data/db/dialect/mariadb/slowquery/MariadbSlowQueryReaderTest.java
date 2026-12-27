/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.slowquery;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;

class MariadbSlowQueryReaderTest {

	@Test
	void supportedVersions() {
		for (int[] version : new int[][] { { 10, 5, 0 }, { 10, 6, 20 }, { 10, 11, 9 }, { 11, 4, 2 }, { 11, 8, 3 },
				{ 12, 1, 2 } }) {
			assertInstanceOf(MariadbSlowQueryReader.class, DialectResolver.getInstance()
					.getDialect("MariaDB", version[0], version[1], version[2]).createSlowQueryReader());
		}
		assertNull(DialectResolver.getInstance().getDialect("MariaDB", 10, 4, 34).createSlowQueryReader());
	}
}
