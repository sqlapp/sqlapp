/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.bulk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.Connection;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.migration.AtomicTableReplacementProvider;

class SapHanaAtomicTableReplacementProviderTest {
	@Test
	void statements() {
		var dialect = DialectResolver.getInstance().getDialect("HDB", 2, 0);
		var provider = AtomicTableReplacementProvider.resolve(dialect);
		assertInstanceOf(SapHanaAtomicTableReplacementProvider.class, provider);
		assertEquals(Connection.TRANSACTION_READ_COMMITTED, provider.transactionIsolation());
		assertEquals(List.of("LOCK TABLE \"S\".\"a\"\"b\" IN EXCLUSIVE MODE", "LOCK TABLE \"S\".\"z\" IN EXCLUSIVE MODE"),
				provider.lockSql(dialect, List.of(table("z"), table("a\"b"), table("z"))));
		assertThrows(IllegalArgumentException.class, () -> provider.lockSql(dialect, List.of(new Table("z"))));
	}

	/** The staging tables are dropped with the shared factory. */
	@Test
	void dropTable() {
		var dialect = DialectResolver.getInstance().getDialect("HDB", 2, 0);
		var operations = dialect.createSqlFactoryRegistry().createSql(table("z"), SqlType.DROP);
		assertEquals("DROP TABLE S.\"z\"", operations.get(0).getSqlText().replaceAll("\\s+", " "));
	}

	private static Table table(String name) {
		return new Table(name).setSchemaName("S");
	}
}
