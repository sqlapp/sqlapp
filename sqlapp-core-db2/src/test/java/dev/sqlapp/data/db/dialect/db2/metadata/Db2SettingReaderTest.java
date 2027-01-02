/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.dialect.DialectResolver;

class Db2SettingReaderTest {
	@ParameterizedTest
	@CsvSource({ "8,2,false", "9,1,true", "9,7,true", "10,1,true", "10,5,true", "11,1,true", "11,5,true", "12,1,true" })
	void readsTheConfigurationFrom91(int major, int minor, boolean expected) {
		var reader = DialectResolver.getInstance().getDialect("DB2/LINUXX8664", major, minor).getCatalogReader()
				.getSettingReader();
		assertEquals(expected, reader instanceof Db2SettingReader);
	}
}
