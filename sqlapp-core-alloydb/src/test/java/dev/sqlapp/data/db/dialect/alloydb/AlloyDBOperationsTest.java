/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.alloydb;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.alloydb.maintenance.AlloyDBIndexMaintenanceSupport;
import dev.sqlapp.data.db.dialect.postgres.slowquery.PostgresSlowQueryReader;

/** Operational features that AlloyDB reuses from PostgreSQL. */
class AlloyDBOperationsTest {

	@ParameterizedTest
	@ValueSource(ints = { 15, 16, 17 })
	void enablesIndexMaintenanceAndSlowQueryReport(int major) {
		Dialect dialect = DialectResolver.getInstance().getDialect("AlloyDB", major, 0, null);
		assertInstanceOf(AlloyDB.class, dialect);
		assertInstanceOf(AlloyDBIndexMaintenanceSupport.class, dialect.createIndexMaintenanceSupport());
		assertInstanceOf(PostgresSlowQueryReader.class, dialect.createSlowQueryReader());
	}
}
