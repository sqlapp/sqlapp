/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hirdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;

class HiRDBInListLimitTest {
	@Test
	void oneListTakes30000Elements() {
		assertEquals(30000, DialectHolder.defaultDialect.getMaxInListSize());
	}
}
