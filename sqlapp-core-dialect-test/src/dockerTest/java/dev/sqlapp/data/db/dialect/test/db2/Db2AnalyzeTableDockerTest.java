/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.db2;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.db2.sql.Db2AnalyzeTableFactory;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/** Disposable containers only; no configured external database. */
class Db2AnalyzeTableDockerTest {
	private static final String SCHEMA = "S'\".名";
	private static final String NAME = "t'\".名";

	@ParameterizedTest
	@ValueSource(strings = { "icr.io/db2_community/db2:11.5.8.0", "icr.io/db2_community/db2:12.1.5.0" })
	void gathersTableIndexAndDistributionStatistics(String image) throws Exception {
		try (var container = new SqlReadyDb2Container(image)) {
			container.start();
			try (var connection = container.createConnection(""); var sql = connection.createStatement()) {
				System.out.println("Db2 statistics verification: " + connection.getMetaData().getDatabaseProductVersion());
				String schema = quote(SCHEMA);
				String target = schema + "." + quote(NAME);
				sql.execute("CREATE SCHEMA " + schema);
				sql.execute("CREATE TABLE " + target + " (id INTEGER NOT NULL PRIMARY KEY, kind INTEGER)");
				sql.execute("CREATE TABLE " + schema + ".PLAIN (id INTEGER)");
				sql.execute("INSERT INTO " + target + " WITH n(i) AS (VALUES 1 UNION ALL SELECT i + 1 FROM n WHERE i < 200)"
						+ " SELECT i, MOD(i, 5) FROM n");
				var table = new Table(NAME).setSchemaName(SCHEMA);
				var factory = (Db2AnalyzeTableFactory) DialectResolver.getInstance().getDialect(connection)
						.createSqlFactoryRegistry().getSqlFactory(table, SqlType.ANALYZE);
				factory.getOptions().setDecorateSchemaName(true);

				factory.setDistribution(false);
				factory.setIndexes(false);
				assertEquals(-1, card(connection, NAME));
				sql.execute(factory.createSql(table).getFirst().getSqlText());
				assertEquals(200, card(connection, NAME));
				assertEquals(-1, indexCard(connection));
				assertEquals(0, distributions(connection));

				factory.setDistribution(true);
				factory.setIndexes(true);
				sql.execute(factory.createSql(table).getFirst().getSqlText());
				assertEquals(200, indexCard(connection));
				assertTrue(distributions(connection) > 0);

				// A table without indexes, named through CURRENT SCHEMA
				sql.execute("SET CURRENT SCHEMA = " + schema);
				factory.getOptions().setDecorateSchemaName(false);
				sql.execute(factory.createSql(new Table("PLAIN")).getFirst().getSqlText());
				assertEquals(0, card(connection, "PLAIN"));
				factory.setSamplePercent(50.5);
				sql.execute(factory.createSql(table).getFirst().getSqlText());
				factory.setSamplePercent(null);

				// Gathering without distribution statistics drops the existing ones
				factory.setDistribution(false);
				sql.execute(factory.createSql(table).getFirst().getSqlText());
				assertEquals(0, distributions(connection));
				assertThrows(SQLException.class,
						() -> sql.execute(factory.createSql(new Table("MISSING")).getFirst().getSqlText()));
			}
		}
	}

	private static String quote(String name) {
		return "\"" + name.replace("\"", "\"\"") + "\"";
	}

	private static long card(Connection connection, String name) throws SQLException {
		return number(connection, "SELECT CARD FROM SYSCAT.TABLES WHERE TABSCHEMA = ? AND TABNAME = ?", name);
	}

	private static long indexCard(Connection connection) throws SQLException {
		return number(connection, "SELECT FULLKEYCARD FROM SYSCAT.INDEXES WHERE TABSCHEMA = ? AND TABNAME = ?", NAME);
	}

	private static long distributions(Connection connection) throws SQLException {
		return number(connection, "SELECT COUNT(*) FROM SYSCAT.COLDIST WHERE TABSCHEMA = ? AND TABNAME = ?"
				+ " AND COLVALUE IS NOT NULL", NAME);
	}

	private static long number(Connection connection, String query, String name) throws SQLException {
		try (var statement = connection.prepareStatement(query)) {
			statement.setString(1, SCHEMA);
			statement.setString(2, name);
			try (var rows = statement.executeQuery()) {
				assertTrue(rows.next());
				return rows.getLong(1);
			}
		}
	}
}
