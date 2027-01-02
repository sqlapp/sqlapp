/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.db2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Setting;

/** Disposable containers only; no configured external database. */
class Db2SettingDockerTest {
	@ParameterizedTest
	@ValueSource(strings = { "icr.io/db2_community/db2:11.5.8.0", "icr.io/db2_community/db2:12.1.5.0" })
	void readsTheDatabaseAndInstanceConfiguration(String image) throws Exception {
		try (var container = new SqlReadyDb2Container(image)) {
			container.start();
			// The setup of the image goes on after the first connection and sets parameters itself
			for (int i = 0; i < 300 && !container.getLogs().contains("Setup has completed"); i++) {
				Thread.sleep(1000);
			}
			assertTrue(container.getLogs().contains("Setup has completed"));
			container.execInContainer("sh", "-c", "useradd plain && echo plain:plainpw1 | chpasswd");
			try (var connection = container.createConnection(""); var sql = connection.createStatement()) {
				sql.execute("CALL SYSPROC.ADMIN_CMD('UPDATE DB CFG USING DLCHKTIME 23000 IMMEDIATE')");
				// Db2 uses the new log file size after the next activation
				sql.execute("CALL SYSPROC.ADMIN_CMD('UPDATE DB CFG USING LOGFILSIZ 2345')");
				List<Setting> settings = read(connection, null);
				var byName = settings.stream().collect(Collectors.toMap(Setting::getName, Function.identity()));
				assertTrue(settings.size() > 250, settings.size() + " settings");
				assertEquals("23000", byName.get("db.dlchktime").getValue());
				var log = byName.get("db.logfilsiz");
				assertEquals("2345", log.getSpecifics().get("DEFERRED_VALUE"));
				assertFalse("2345".equals(log.getValue()));
				assertEquals("AUTOMATIC", byName.get("db.applheapsz").getSpecifics().get("VALUE_FLAGS"));
				assertNull(byName.get("db.dlchktime").getSpecifics().get("VALUE_FLAGS"));
				assertNotNull(byName.get("dbm.svcename").getValue());
				assertTrue(byName.containsKey("db.indexrec") && byName.containsKey("dbm.indexrec"));
				Setting copy = SchemaUtils.readXml(new StringReader(log.asXml()));
				assertEquals(log, copy);
				assertEquals(List.of("db.locktimeout"),
						read(connection, "db.locktimeout").stream().map(Setting::getName).toList());

				// A user without the privilege gets no settings, and no failure
				// The 12.1 image does not let every user connect
				sql.execute("GRANT CONNECT ON DATABASE TO USER plain");
				try (var plain = DriverManager.getConnection(container.getJdbcUrl(), "plain", "plainpw1")) {
					assertEquals(settings.size(), read(plain, null).size());
					sql.execute("REVOKE SELECT ON SYSIBMADM.DBMCFG FROM PUBLIC");
					assertEquals(List.of(), read(plain, null));
				}
			}
		}
	}

	private static List<Setting> read(Connection connection, String name) {
		var reader = DialectResolver.getInstance().getDialect(connection).getCatalogReader().getSettingReader();
		reader.setObjectName(name);
		return reader.getAllFull(connection);
	}
}
