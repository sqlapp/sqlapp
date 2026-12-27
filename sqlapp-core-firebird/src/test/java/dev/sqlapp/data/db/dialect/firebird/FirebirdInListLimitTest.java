/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird;

import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;

class FirebirdInListLimitTest {
	@Test
	void limitGrowsInFirebird5() {
		assertEquals(1499, new Firebird40(() -> null).getMaxInListSize());
		assertEquals(65535, new Firebird50(() -> null).getMaxInListSize());
	}
}
