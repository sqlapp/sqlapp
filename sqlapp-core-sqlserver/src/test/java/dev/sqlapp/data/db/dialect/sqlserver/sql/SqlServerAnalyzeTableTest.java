package dev.sqlapp.data.db.dialect.sqlserver.sql;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

class SqlServerAnalyzeTableTest {
	@ParameterizedTest
	@ValueSource(ints = {9, 10, 11, 12, 13, 14, 15, 16, 17})
	void generatesQuotedTableOperationAcrossVersions(int major) {
		final var registry = DialectResolver.getInstance()
				.getDialect("Microsoft SQL Server", major, 0, 0).createSqlFactoryRegistry();
		final var table = new Table("table].名").setSchemaName("schema].名");
		registry.getOptions().setDecorateSchemaName(true);
		final var operations = registry.createSqlRequired(table, SqlType.ANALYZE);
		assertEquals(1, operations.size());
		assertEquals(SqlType.ANALYZE, operations.getFirst().getSqlType());
		assertEquals("UPDATE STATISTICS [schema]].名].[table]].名]", operations.getFirst().getSqlText());
		registry.getOptions().setDecorateSchemaName(false);
		assertEquals("UPDATE STATISTICS [table]].名]",
				registry.createSqlRequired(table, SqlType.ANALYZE).getFirst().getSqlText());
	}

	@Test
	void leavesSqlServer2000Unchanged() {
		final var registry = DialectResolver.getInstance()
				.getDialect("Microsoft SQL Server", 8, 0, 0).createSqlFactoryRegistry();
		assertFalse(registry.getSqlFactory(new Table("t"), SqlType.ANALYZE)
				instanceof SqlServerAnalyzeTableFactory);
	}

	@Test
	void rejectsMissingTableName() {
		final var registry = DialectResolver.getInstance()
				.getDialect("Microsoft SQL Server", 17, 0, 0).createSqlFactoryRegistry();
		assertThrows(IllegalArgumentException.class,
				() -> registry.createSqlRequired(new Table(), SqlType.ANALYZE));
	}
}
