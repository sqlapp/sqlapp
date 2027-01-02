/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.sql.SQLException;

import org.firebirdsql.gds.impl.DbAttachInfo;
import org.firebirdsql.gds.ng.FbConnectionProperties;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.firebird.DialectHolder;
import dev.sqlapp.data.db.maintenance.TableIdentity;

class FirebirdIndexMaintenanceSupportTest {
	private static final String GSTAT = """
			Database "/data/test.fdb"
			Analyzing database pages ...
			T (128)

			    Index ODD (9) NAME (0)
				Root page: 265, depth: 2, leaf buckets: 9, nodes: 12500
				Average node length: 5.41, total dup: 0, max dup: 0
				Fill distribution:
				     0 - 19% = 0
				    20 - 39% = 9
				    40 - 59% = 0
				    60 - 79% = 0
				    80 - 99% = 0

			    Index T_V (2)
				Root page: 269, depth: 2, leaf buckets: 4, nodes: 12500
				Fill distribution:
				     0 - 19% = 1
				    20 - 39% = 0
				    40 - 59% = 0
				    60 - 79% = 0
				    80 - 99% = 3

			Child T (129)

			    Index RDB$PRIMARY1 (0)
				Root page: 236, depth: 1, leaf buckets: 1, nodes: 0
				Fill distribution:
				     0 - 19% = 1
				    20 - 39% = 0
				    40 - 59% = 0
				    60 - 79% = 0
				    80 - 99% = 0
			""";

	@Test
	void readsTheOutputOfGstat() {
		var leaves = FirebirdIndexMaintenanceSupport.leaves(GSTAT.lines().toList());
		assertEquals(3, leaves.size());
		assertEquals(new FirebirdIndexMaintenanceSupport.Leaves(9, 30), leaves.get("128/0"));
		assertEquals(new FirebirdIndexMaintenanceSupport.Leaves(4, 70), leaves.get("128/2"));
		assertEquals(1, leaves.get("129/0").pages());
		var table = new TableIdentity(128, "", "T");
		var sparse = FirebirdIndexMaintenanceSupport.measurement(table, "ODD", 1, false, false, leaves.get("128/0"));
		assertEquals(70, sparse.fragmentation());
		assertEquals("T.ODD#1", sparse.key());
		assertEquals(0, FirebirdIndexMaintenanceSupport.measurement(table, "T_V", 2, false, true, leaves.get("128/2"))
				.fragmentation());
		assertFalse(FirebirdIndexMaintenanceSupport.measurement(table, "OFF", 3, true, false, null).measured());
	}

	@Test
	void findsTheServerOfTheConnection() throws SQLException {
		for (String url : new String[] { "//db.local:3051/alias", "db.local/3051:C:/data/test.fdb" }) {
			var login = new FbConnectionProperties();
			login.setDatabaseName(url);
			DbAttachInfo server = FirebirdIndexMaintenanceSupport.server(login);
			assertEquals("db.local", server.serverName());
			assertEquals(3051, server.portNumber());
		}
		var login = new FbConnectionProperties();
		login.setServerName("db.local");
		login.setPortNumber(3052);
		login.setDatabaseName("C:/data/test.fdb");
		assertEquals(3052, FirebirdIndexMaintenanceSupport.server(login).portNumber());
	}

	@Test
	void isAvailableFrom40() {
		assertNull(DialectHolder.defaultDialect30.createIndexMaintenanceSupport());
		assertInstanceOf(FirebirdIndexMaintenanceSupport.class,
				DialectHolder.defaultDialect50.createIndexMaintenanceSupport());
	}
}
