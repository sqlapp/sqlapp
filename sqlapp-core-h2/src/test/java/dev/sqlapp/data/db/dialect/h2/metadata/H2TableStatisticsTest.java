/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.metadata;

import static dev.sqlapp.data.db.dialect.h2.metadata.H2DialectRoundTripTest.read;
import static org.junit.jupiter.api.Assertions.*;

import java.sql.DriverManager;

import org.junit.jupiter.api.Test;

class H2TableStatisticsTest {
	@Test
	void readsTheRowCountUnderTheSharedKey() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:h2:mem:"); var statement = connection.createStatement()) {
			statement.execute("CREATE TABLE T(A INT)");
			statement.execute("INSERT INTO T SELECT X FROM SYSTEM_RANGE(1, 25)");
			assertEquals(25L, read(connection, "PUBLIC").getTables().get("T").getStatistics().getRowCount());
		}
	}
}
