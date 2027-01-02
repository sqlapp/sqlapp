/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.metadata;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class MySqlIndexSizesTest {
	@Test
	void partitionsAreAddedUp() {
		Map<List<String>, Long> sizes = new HashMap<>();
		MySqlIndexSizes.add(sizes, "db", "t#P#p0", "ix", 10);
		MySqlIndexSizes.add(sizes, "db", "t#p#p1#sp#s0", "ix", 5);
		MySqlIndexSizes.add(sizes, "db", "other", "ix", 7);
		assertEquals(Map.of(List.of("db", "t", "ix"), 15L, List.of("db", "other", "ix"), 7L), sizes);
	}

	@Test
	void onlyAMissingPrivilegeOrTableLeavesTheSizesUnknown() {
		for (int code : new int[] { 1044, 1142, 1143, 1146 }) {
			List<String> log = new ArrayList<>();
			MySqlIndexSizes.read(() -> {
				throw new IllegalStateException(new SQLException("denied", "42000", code));
			}, log::add);
			assertEquals(1, log.size());
		}
		assertThrows(IllegalStateException.class, () -> MySqlIndexSizes.read(() -> {
			throw new IllegalStateException(new SQLException("gone", "08S01", 2013));
		}, message -> fail(message)));
	}
}
