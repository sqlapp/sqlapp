/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase.model;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.sybase.DialectHolder;
import dev.sqlapp.data.db.dialect.sybase.model.SybaseModelCatalog.StoredColumn;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelUnitTestDefinition;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

class SybaseMigrationModelExecutorTest {
	private final SybaseMigrationModelExecutor executor = new SybaseMigrationModelExecutor(
			DialectHolder.defaultDialect);

	@Test
	void providerServesAdaptiveServerEnterprise() {
		var provider = ServiceLoader.load(MigrationModelExecutorProvider.class).stream()
				.map(ServiceLoader.Provider::get).filter(SybaseMigrationModelExecutorProvider.class::isInstance)
				.findFirst().orElseThrow();
		var dialect = DialectResolver.getInstance().getDialect("ASE", 16, 0, null);
		assertTrue(provider.supports(dialect));
		assertFalse(provider.supports(DialectResolver.getInstance().getDialect("Microsoft SQL Server", 16, 0, null)));
		assertInstanceOf(SybaseMigrationModelExecutor.class, provider.create(dialect));
		assertFalse(executor.supportsTransactions());
	}

	@Test
	void identifiersAreBracketedAndRelationsHaveNoSchema() {
		assertEquals("[Order]", executor.identifier("Order"));
		assertEquals("[Order]", executor.identifier("[Order]"));
		assertEquals("[" + "a".repeat(255) + "]", executor.identifier("a".repeat(255)));
		for (String name : new String[] { "a".repeat(256), "a]b", "#temp", "" })
			assertThrows(IllegalArgumentException.class, () -> executor.identifier(name), name);
		assertEquals("[Order]", executor.relation(
				new MigrationModel("Order", null, "SELECT 1", MigrationModel.Materialization.TABLE, Map.of())));
		assertThrows(IllegalArgumentException.class, () -> executor.relation(
				new MigrationModel("Order", "dbo", "SELECT 1", MigrationModel.Materialization.TABLE, Map.of())));
	}

	@Test
	void fixturesAndPredicatesUseTransactSql() {
		String rows = executor.fixtureRelation(MigrationModelUnitTestDefinition.Fixture.rows(List.of("id", "flag"),
				List.of(List.of(1, true), List.of(2, "b'c"))));
		assertEquals("(SELECT 1 AS [id],1 AS [flag] UNION ALL SELECT 2 AS [id],'b''c' AS [flag])", rows);
		String empty = executor
				.fixtureRelation(MigrationModelUnitTestDefinition.Fixture.rows(List.of("id"), List.of()));
		assertEquals("(SELECT NULL AS [id] WHERE 1=0)", empty);
		assertEquals("CASE WHEN (x > 0) THEN 0 ELSE 1 END = 1", executor.predicateNotTrue("x > 0"));
		assertEquals("0", executor.dataTestLiteral(false));
		assertEquals("(CASE WHEN a = b THEN 0 WHEN a IS NULL AND b IS NULL THEN 0 ELSE 1 END = 1)",
				SybaseMigrationModelExecutor.different("a", "b"));
	}

	@Test
	void lineageAcceptsRunnerFingerprints() {
		assertTrue(SybaseMigrationModelExecutor.LINEAGE.matcher("sha256:" + "a".repeat(64)).matches());
		assertFalse(SybaseMigrationModelExecutor.LINEAGE.matcher("has space").matches());
		assertFalse(SybaseMigrationModelExecutor.LINEAGE.matcher("x".repeat(129)).matches());
	}

	@Test
	void catalogColumnsBecomeSchemaColumnsWithExactTemporalTypes() {
		var dialect = DialectHolder.defaultDialect;
		record Case(StoredColumn stored, DataType type, Long length, String sql) {
		}
		for (var test : List.of(
				new Case(new StoredColumn("d", "date", 4, null, null, true, false, false, 3), DataType.DATE, null,
						"DATE"),
				new Case(new StoredColumn("t", "time", 4, null, null, true, false, false, 3), DataType.TIME, 3L,
						"TIME"),
				new Case(new StoredColumn("bt", "bigtime", 8, null, null, true, false, false, 3), DataType.TIME, 6L,
						"BIGTIME"),
				new Case(new StoredColumn("b", "bigdatetime", 8, null, null, true, false, false, 3), DataType.TIMESTAMP,
						6L, "BIGDATETIME"),
				new Case(new StoredColumn("u", "univarchar", 20, null, null, true, false, false, 3), DataType.NVARCHAR,
						10L, "UNIVARCHAR(10)"),
				new Case(new StoredColumn("n", "nvarchar", 30, null, null, true, false, false, 3), DataType.NVARCHAR,
						10L, "NVARCHAR(10)"),
				new Case(new StoredColumn("s", "sysname", 30, null, null, false, false, false, 3), DataType.VARCHAR,
						30L, "VARCHAR(30)"),
				new Case(new StoredColumn("m", "numeric", 7, 12, 3, true, false, false, 3), DataType.NUMERIC, 12L,
						"NUMERIC(12,3)"),
				new Case(new StoredColumn("f", "float", 8, null, null, true, false, false, 3), DataType.FLOAT, 48L,
						"FLOAT(48)"),
				new Case(new StoredColumn("y", "tinyint", 1, null, null, true, false, false, 3), DataType.UTINYINT,
						null, "TINYINT"))) {
			Column column = test.stored().column(dialect);
			assertEquals(test.type(), column.getDataType(), test.stored().typeName());
			assertEquals(test.length(), column.getLength(), test.stored().typeName());
			assertEquals(test.sql(), executor.type(column), test.stored().typeName());
		}
		// The executor refuses OTHER: it is not among the Transform types.
		assertEquals(DataType.OTHER,
				new StoredColumn("x", "my_domain", 4, null, null, true, false, false, 3).column(dialect).getDataType());
	}

	@Test
	void shapesCompareNullabilityIdentityAndComputedColumns() {
		var column = new StoredColumn("OBJECT_NAME", "varchar", 255, null, null, false, false, false, 3);
		assertEquals(SybaseMigrationModelExecutor.STATE_SHAPE.getFirst(), column.shape(true));
		assertEquals("OBJECT_NAME:varchar(255,null,null)", column.shape(false));
		assertEquals("id:int(4,null,null):NOT NULL:IDENTITY",
				new StoredColumn("id", "INT", 4, null, null, false, true, false, 3).shape(true));
	}

	@Test
	void declaredBitColumnsMustBeNotNull() {
		var flag = new dev.sqlapp.data.schemas.migration.MigrationModelColumn("flag", DataType.BOOLEAN, null, null,
				false);
		var model = new MigrationModel("Flags", null, "SELECT 1 AS flag", MigrationModel.Materialization.TABLE,
				Map.of(), List.of(flag), List.of());
		// validateModels checks the declared columns before it reads the connection.
		var failure = assertThrows(IllegalArgumentException.class,
				() -> executor.validateModels(new AutoCommit().proxy(), List.of(model)));
		assertTrue(failure.getMessage().contains("BIT"), failure.getMessage());
	}

	/**
	 * A connection that reports auto-commit and the ASE version, and nothing else.
	 */
	static final class AutoCommit {
		java.sql.Connection proxy() {
			return (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { java.sql.Connection.class },
					(self, method, arguments) -> switch (method.getName()) {
					case "getAutoCommit" -> true;
					case "isReadOnly" -> false;
					case "createStatement" -> statement();
					default -> throw new UnsupportedOperationException(method.getName());
					});
		}

		private java.sql.Statement statement() {
			return (java.sql.Statement) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { java.sql.Statement.class },
					(self, method, arguments) -> switch (method.getName()) {
					case "executeQuery" -> rows();
					case "close" -> null;
					default -> throw new UnsupportedOperationException(method.getName());
					});
		}

		private java.sql.ResultSet rows() {
			return (java.sql.ResultSet) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
					new Class<?>[] { java.sql.ResultSet.class },
					(self, method, arguments) -> switch (method.getName()) {
					case "next" -> true;
					case "getInt" -> SybaseMigrationModelExecutor.MINIMUM_VERSION;
					case "getString" -> "sqlapp";
					case "close" -> null;
					default -> throw new UnsupportedOperationException(method.getName());
					});
		}
	}
}
