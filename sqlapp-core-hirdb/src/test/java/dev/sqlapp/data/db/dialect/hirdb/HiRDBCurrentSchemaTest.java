/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hirdb;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class HiRDBCurrentSchemaTest {
	@Test
	void serverIdentifierIsPreservedWithoutCallingGetSchemaOrMetadata() throws Exception {
		assertEquals("Mixed Case", read(new String[] { "Mixed Case" }));
	}

	@Test
	void missingEmptyAndAmbiguousServerIdentifiersFailExplicitly() {
		for (String[] rows : new String[][] { {}, { null }, { " " }, { "A", "B" } })
			assertThrows(SQLException.class, () -> read(rows));
	}

	@Test
	void advertisesTheDocumentedType4FetchLimit() {
		assertEquals(4096, DialectHolder.defaultDialect.getMaxFetchSize());
	}

	private String read(String[] names) throws Exception {
		var position = new AtomicInteger(-1);
		var closed = new AtomicInteger();
		var rows = proxy(ResultSet.class, (object, method, args) -> switch (method.getName()) {
		case "next" -> position.incrementAndGet() < names.length;
		case "getString" -> names[position.get()];
		case "close" -> { closed.incrementAndGet(); yield null; }
		default -> throw new AssertionError(method.getName());
		});
		var statement = proxy(Statement.class, (object, method, args) -> switch (method.getName()) {
		case "executeQuery" -> {
			assertEquals("SELECT USER FROM MASTER.SQL_TABLES WHERE TABLE_SCHEMA='MASTER' AND TABLE_NAME='SQL_TABLES'", args[0]);
			yield rows;
		}
		case "close" -> { closed.incrementAndGet(); yield null; }
		default -> throw new AssertionError(method.getName());
		});
		var connection = proxy(Connection.class, (object, method, args) -> {
			if (method.getName().equals("createStatement")) return statement;
			throw new AssertionError("Must use server USER instead of " + method.getName());
		});
		try {
			return DialectHolder.defaultDialect.getCatalogReader().getSchemaReader().getCurrentSchemaName(connection);
		} finally {
			assertEquals(2, closed.get());
		}
	}

	private <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
		return type.cast(Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { type }, handler));
	}
}
