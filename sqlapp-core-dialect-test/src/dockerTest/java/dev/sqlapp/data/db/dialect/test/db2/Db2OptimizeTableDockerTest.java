/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.db2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.sql.Statement;

import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.db2.sql.Db2OptimizeTableFactory;
import dev.sqlapp.data.db.dialect.db2.sql.Db2OptimizeTableFactory.Mode;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.Table;

/** REORG TABLE and SET INTEGRITY on disposable containers; no configured external database. */
class Db2OptimizeTableDockerTest {

	@ParameterizedTest
	@ValueSource(strings = { "icr.io/db2_community/db2:11.5.8.0", "icr.io/db2_community/db2:12.1.5.0" })
	void reorganizesTablesAndValidatesConstraints(String image) throws Exception {
		try (var container = new SqlReadyDb2Container(image)) {
			container.start();
			// The image accepts connections before it has configured the database
			for (int i = 0; i < 300 && !container.getLogs().contains("Setup has completed"); i++) {
				Thread.sleep(1000L);
			}
			try (var connection = container.createConnection(""); var sql = connection.createStatement()) {
				sql.execute("CREATE TABLE APP.\"reorg ' t\" (ID INT NOT NULL PRIMARY KEY, F CHAR(200))");
				sql.execute("CREATE TABLE APP.MDC (ID INT, D INT, F CHAR(200)) ORGANIZE BY DIMENSIONS (D)");
				var dialect = DialectResolver.getInstance().getDialect(connection);
				var table = new Table("reorg ' t").setSchemaName("APP");
				var factory = (Db2OptimizeTableFactory) dialect.createSqlFactoryRegistry().getSqlFactory(table,
						SqlType.OPTIMIZE);
				factory.getOptions().setDecorateSchemaName(true);

				// 1. Classic: the pages of deleted rows are released before the call returns
				fill(sql, "APP.\"reorg ' t\"", "I, 'x'");
				long before = pages(sql, "reorg ' t");
				run(sql, factory, table);
				assertTrue(pages(sql, "reorg ' t") * 2 < before, before + " KB before");
				assertEquals(1000, number(sql, "SELECT COUNT(*) FROM APP.\"reorg ' t\""));

				// 2. In place: the call returns, and the reorganization completes later
				sql.execute("DELETE FROM APP.\"reorg ' t\"");
				fill(sql, "APP.\"reorg ' t\"", "I, 'x'");
				before = pages(sql, "reorg ' t");
				factory.setMode(Mode.INPLACE);
				run(sql, factory, table);
				for (int i = 0; i < 120 && pages(sql, "reorg ' t") * 2 >= before; i++) {
					Thread.sleep(500L);
				}
				assertTrue(pages(sql, "reorg ' t") * 2 < before, before + " KB before");

				// 3. Extents of a clustered table
				fill(sql, "APP.MDC", "I, MOD(I, 10), 'x'");
				before = pages(sql, "MDC");
				factory.setMode(Mode.RECLAIM_EXTENTS);
				run(sql, factory, new Table("MDC").setSchemaName("APP"));
				assertTrue(pages(sql, "MDC") < before, before + " KB before");

				// 4. Constraints added while checking was off
				sql.execute("CREATE TABLE APP.PARENT (ID INT NOT NULL PRIMARY KEY)");
				sql.execute("INSERT INTO APP.PARENT VALUES 1");
				var registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);
				String valid = unchecked(sql, registry, "VALID", 1);
				assertEquals(-668, error(() -> number(sql, "SELECT COUNT(*) FROM APP.VALID")));
				sql.execute(valid);
				assertEquals(1, number(sql, "SELECT COUNT(*) FROM APP.VALID"));
				assertEquals(-3600, error(() -> sql.execute(valid)), "nothing left to check");
				String orphan = unchecked(sql, registry, "ORPHAN", 2);
				assertEquals(-3603, error(() -> sql.execute(orphan)), "a row violates the foreign key");
				assertEquals(-668, error(() -> number(sql, "SELECT COUNT(*) FROM APP.ORPHAN")));
			}
		}
	}

	/** Creates a table with a row that its two constraints were not checked against. */
	private static String unchecked(Statement sql, SqlFactoryRegistry registry, String name, int value)
			throws SQLException {
		sql.execute("CREATE TABLE APP." + name + " (A INT)");
		sql.execute("INSERT INTO APP." + name + " VALUES " + value);
		sql.execute("SET INTEGRITY FOR APP." + name + " OFF");
		sql.execute("ALTER TABLE APP." + name + " ADD CONSTRAINT " + name + "_C CHECK (A > 0)");
		sql.execute("ALTER TABLE APP." + name + " ADD CONSTRAINT " + name + "_F FOREIGN KEY (A) REFERENCES APP.PARENT");
		var table = new Table(name).setSchemaName("APP");
		var check = new CheckConstraint(name + "_C", "A > 0");
		table.getConstraints().add(check);
		return registry.createSqlRequired(check, SqlType.VALIDATE_CONSTRAINT).getFirst().getSqlText();
	}

	private static int error(Executable executable) {
		return assertThrows(SQLException.class, executable).getErrorCode();
	}

	/** Inserts 20000 rows and deletes all but 1000 of them. */
	private static void fill(Statement sql, String table, String columns) throws SQLException {
		sql.execute("INSERT INTO " + table + " WITH N(I) AS (VALUES BIGINT(1) UNION ALL SELECT I + 1 FROM N "
				+ "WHERE I < 20000) SELECT " + columns + " FROM N");
		sql.execute("DELETE FROM " + table + " WHERE ID > 1000");
	}

	private static void run(Statement sql, Db2OptimizeTableFactory factory, Table table) throws SQLException {
		sql.execute(factory.createSql(table).getFirst().getSqlText());
	}

	private static long pages(Statement sql, String table) throws SQLException {
		return number(sql, "SELECT SUM(DATA_OBJECT_P_SIZE) FROM TABLE(SYSPROC.ADMIN_GET_TAB_INFO('APP', '"
				+ table.replace("'", "''") + "'))");
	}

	private static long number(Statement sql, String query) throws SQLException {
		try (var rows = sql.executeQuery(query)) {
			assertTrue(rows.next());
			return rows.getLong(1);
		}
	}
}
