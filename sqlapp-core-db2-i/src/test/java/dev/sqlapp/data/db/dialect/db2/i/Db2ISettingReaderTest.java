/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.db2.i.metadata.Db2ISettingReader;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Setting;

class Db2ISettingReaderTest {
	@ParameterizedTest
	@ValueSource(ints = { 4, 5, 6 })
	void supportedReleasesExposeTheProductSpecificReader(int minor) {
		assertInstanceOf(Db2ISettingReader.class,
				DialectResolver.getInstance().getDialect("db2-i", 7, minor).getCatalogReader().getSettingReader());
	}

	@Test
	void preservesValuesAndUnavailableMarkersInOneQueryAndXml() throws Exception {
		var calls = new AtomicInteger();
		var bindings = new ArrayList<String>();
		var reader = new Db2I75().getCatalogReader().getSettingReader();
		var values = reader.getAllFull(connection(calls, bindings, false));
		assertEquals(1, calls.get());
		assertEquals(5, values.size());
		assertEquals("12345678901234567890", values.get(0).getValue());
		assertEquals(" a  b  ", values.get(1).getValue());
		assertNull(values.get(2).getValue());
		assertEquals("*NOTAVL", values.get(2).getDisplayValue());
		assertNull(values.get(3).getValue());
		assertEquals("-1", values.get(3).getDisplayValue());
		assertEquals("-1", values.get(4).getValue(), "A legitimate -1 must not be treated as an audit sentinel");
		for (var value : values) {
			Setting copy = SchemaUtils.readXml(new StringReader(value.asXml()));
			assertEquals(value, copy);
		}
	}

	@Test
	void bindsTheNameFilterAndPropagatesQueryFailure() {
		var calls = new AtomicInteger();
		var bindings = new ArrayList<String>();
		var reader = new Db2I75().getCatalogReader().getSettingReader();
		reader.setObjectName("QCCSID");
		reader.getAllFull(connection(calls, bindings, false));
		assertEquals(List.of("QCCSID"), bindings);
		assertEquals(1, calls.get());
		assertThrows(RuntimeException.class, () -> reader.getAllFull(connection(calls, bindings, true)));
	}

	private static Connection connection(AtomicInteger calls, List<String> bindings, boolean fail) {
		return Db2I75Test.proxy(Connection.class, (proxy, method, args) -> switch (method.getName()) {
		case "getMetaData" -> Db2I75Test.metadata("DB2", "QSQ07050");
		case "prepareStatement" -> {
			assertTrue(((String) args[0]).contains("QSYS2.SYSTEM_VALUE_INFO"));
			yield Db2I75Test.proxy(PreparedStatement.class, (statement, operation, parameters) -> {
				if (operation.getName().equals("setString")) bindings.add((String) parameters[1]);
				if (operation.getName().equals("executeQuery")) {
					calls.incrementAndGet();
					if (fail) throw new java.sql.SQLException("Denied", "42501");
					return Db2I75Test.rows(List.of(
							Db2I75Test.row("SYSTEM_VALUE_NAME", "QCCSID", "CURRENT_NUMERIC_VALUE", new BigDecimal("12345678901234567890"), "CURRENT_CHARACTER_VALUE", null),
							Db2I75Test.row("SYSTEM_VALUE_NAME", "QTEXT", "CURRENT_NUMERIC_VALUE", null, "CURRENT_CHARACTER_VALUE", " a  b  "),
							Db2I75Test.row("SYSTEM_VALUE_NAME", "QAUDCTL", "CURRENT_NUMERIC_VALUE", null, "CURRENT_CHARACTER_VALUE", "*NOTAVL"),
							Db2I75Test.row("SYSTEM_VALUE_NAME", "QAUDFRCLVL", "CURRENT_NUMERIC_VALUE", -1, "CURRENT_CHARACTER_VALUE", null),
							Db2I75Test.row("SYSTEM_VALUE_NAME", "QMAXSPLF", "CURRENT_NUMERIC_VALUE", -1, "CURRENT_CHARACTER_VALUE", null)));
				}
				return Db2I75Test.fallback(operation.getReturnType());
			});
		}
		default -> Db2I75Test.fallback(method.getReturnType());
		});
	}
}
