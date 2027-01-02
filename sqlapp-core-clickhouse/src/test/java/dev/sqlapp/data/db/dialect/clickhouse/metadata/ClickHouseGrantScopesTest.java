/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.metadata;

import static org.junit.jupiter.api.Assertions.*;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.dialect.clickhouse.DialectHolder;

class ClickHouseGrantScopesTest {
	@Test
	void batchesDistinctPrincipalsRatherThanQueryingEveryObject() {
		List<String> queries = new ArrayList<>();
		var loader = getClass().getClassLoader();
		ResultSet rows = (ResultSet) Proxy.newProxyInstance(loader, new Class<?>[] { ResultSet.class }, (p, m, a) -> {
			if (m.getName().equals("next")) return false;
			if (m.getName().equals("close")) return null;
			throw new AssertionError(m.getName());
		});
		Statement statement = (Statement) Proxy.newProxyInstance(loader, new Class<?>[] { Statement.class }, (p, m, a) -> {
			if (m.getName().equals("executeQuery")) { queries.add((String) a[0]); return rows; }
			if (m.getName().equals("close")) return null;
			throw new AssertionError(m.getName());
		});
		Connection connection = (Connection) Proxy.newProxyInstance(loader, new Class<?>[] { Connection.class }, (p, m, a) -> {
			if (m.getName().equals("createStatement")) return statement;
			throw new AssertionError(m.getName());
		});
		var principals = new ArrayList<String>();
		for (int i = 0; i < 257; i++) { principals.add("reader_" + i); principals.add("reader_" + i); }
		var result = ClickHouseGrantScopes.read(connection, DialectHolder.defaultDialect, principals);
		assertEquals(2, queries.size());
		assertTrue(queries.stream().allMatch(sql -> sql.startsWith("SHOW GRANTS FOR ")));
		assertTrue(result.accessObjects().isEmpty());
		assertTrue(result.prefixes().isEmpty());
	}

	@Test
	void decodesCanonicalQuotedTargetsAndNeverSilentlyDropsUnknownEscapes() {
		var grant = ClickHouseGrantScopes.accessObjects("GRANT NAMED COLLECTION ON `line\\nquote\\`name` TO reader").getFirst();
		assertEquals("line\nquote`name", grant.getObjectName());
		assertThrows(IllegalArgumentException.class,
				() -> ClickHouseGrantScopes.accessObjects("GRANT NAMED COLLECTION ON `bad\\qname` TO reader"));
	}
}
