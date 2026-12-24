/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.edb.oracle.model;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.edb.oracle.EdbOracle17;
import dev.sqlapp.data.db.dialect.postgres.model.PostgresMigrationModelExecutor;
import dev.sqlapp.data.db.dialect.postgres.model.PostgresMigrationModelExecutorProvider;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.data.schemas.migration.MigrationModelColumn;
import dev.sqlapp.jdbc.transform.MigrationModelExecutionSettings;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorResolver;

class EdbOracleMigrationModelExecutorTest {
	@SuppressWarnings("unchecked")
	private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
		return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, handler);
	}

	/**
	 * A connection that answers the settings query with the given values and any
	 * catalog query with no rows; it fails on anything that would change state.
	 */
	private static Connection connection(boolean pgJdbc, String stmtLevelTx, String redwoodDate, List<String> queries) {
		var metadata = proxy(DatabaseMetaData.class, (p, m, a) -> switch (m.getName()) {
		case "getDatabaseMajorVersion" -> 17;
		case "getDriverName" -> "EDB JDBC Driver";
		default -> throw new AssertionError(m.getName());
		});
		return proxy(Connection.class, (p, m, a) -> switch (m.getName()) {
		case "isWrapperFor" -> pgJdbc;
		case "getMetaData" -> metadata;
		case "createStatement" -> proxy(Statement.class, (s, sm, sa) -> switch (sm.getName()) {
		case "executeQuery" -> {
			String sql = sa[0].toString();
			queries.add(sql);
			boolean settings = sql.equals(EdbOracleMigrationModelExecutor.SETTINGS_SQL);
			int[] position = { 0 };
			yield proxy(ResultSet.class, (r, rm, ra) -> switch (rm.getName()) {
			case "next" -> settings && position[0]++ == 0;
			case "getString" -> ra[0].equals(1) ? stmtLevelTx : redwoodDate;
			case "close" -> null;
			default -> throw new AssertionError(rm.getName());
			});
		}
		case "close" -> null;
		default -> throw new AssertionError(sm.getName());
		});
		default -> throw new AssertionError("Unexpected connection operation: " + m.getName());
		});
	}

	private static MigrationModel dated() {
		return new MigrationModel("orders", "mart", "SELECT 1 AS id, CURRENT_DATE AS ordered",
				MigrationModel.Materialization.TABLE, Map.of(),
				List.of(new MigrationModelColumn("id", DataType.INT, null, null, true),
						new MigrationModelColumn("ordered", DataType.DATE, null, null, false)),
				List.of("id"));
	}

	@Test
	void providerIsDistinctFromOrdinaryPostgres() {
		for (int major : List.of(14, 15, 16, 17, 18)) {
			var dialect = DialectResolver.getInstance().getDialect("edb-oracle", major, 0, null);
			var executor = MigrationModelExecutorResolver.resolve(dialect);
			assertInstanceOf(EdbOracleMigrationModelExecutor.class, executor);
			assertTrue(executor.supportsTransactions());
			assertFalse(executor.supportsTreeSteps());
			assertFalse(new PostgresMigrationModelExecutorProvider().supports(dialect));
			var postgres = DialectResolver.getInstance().getDialect("PostgreSQL", major, 0, null);
			assertFalse(new EdbOracleMigrationModelExecutorProvider().supports(postgres));
			assertInstanceOf(PostgresMigrationModelExecutor.class, MigrationModelExecutorResolver.resolve(postgres));
			assertFalse(MigrationModelExecutorResolver.resolve(postgres) instanceof EdbOracleMigrationModelExecutor);
		}
	}

	@Test
	void ownershipMarkerIsProductSpecific() {
		assertEquals("sqlapp-edb-oracle-transform:1",
				new EdbOracleMigrationModelExecutor(new EdbOracle17()).managementMarkerPrefix());
	}

	@Test
	void settingsProbeIsReadOnlyAndAcceptsPostgresDefaults() throws Exception {
		var queries = new ArrayList<String>();
		var executor = new EdbOracleMigrationModelExecutor(new EdbOracle17());
		executor.validateExecutionConnection(connection(true, "off", "off", queries));
		executor.validateExecutionConnection(connection(true, null, null, queries));
		assertEquals(
				List.of(EdbOracleMigrationModelExecutor.SETTINGS_SQL, EdbOracleMigrationModelExecutor.SETTINGS_SQL),
				queries);
	}

	@Test
	void refusesOtherDriversStatementLevelRollbackAndUnknownSettings() {
		var queries = new ArrayList<String>();
		var executor = new EdbOracleMigrationModelExecutor(new EdbOracle17());
		var driver = assertThrows(IllegalArgumentException.class,
				() -> executor.validateExecutionConnection(connection(false, "off", "off", queries)));
		assertTrue(driver.getMessage().contains("PostgreSQL JDBC driver"), driver.getMessage());
		assertTrue(queries.isEmpty());
		var statementLevel = assertThrows(IllegalArgumentException.class,
				() -> executor.validateExecutionConnection(connection(true, "on", "off", queries)));
		assertTrue(statementLevel.getMessage().contains("edb_stmt_level_tx"), statementLevel.getMessage());
		assertThrows(SQLException.class,
				() -> executor.validateExecutionConnection(connection(true, "maybe", "off", queries)));
		assertThrows(SQLException.class,
				() -> executor.validateExecutionConnection(connection(true, "off", "maybe", queries)));
	}

	@Test
	void redwoodDateRefusesDeclaredDateColumnsOnly() throws Exception {
		var executor = new EdbOracleMigrationModelExecutor(new EdbOracle17());
		var queries = new ArrayList<String>();
		executor.validateModels(connection(true, "off", "off", queries), List.of(dated()));
		var refused = assertThrows(IllegalArgumentException.class,
				() -> executor.validateModels(connection(true, "off", "on", queries), List.of(dated())));
		assertTrue(refused.getMessage().contains("orders.ordered"), refused.getMessage());
		assertTrue(refused.getMessage().contains("TIMESTAMP(0)"), refused.getMessage());
		var timestamp = new MigrationModel("orders", "mart", "SELECT 1 AS id", MigrationModel.Materialization.TABLE,
				Map.of(), List.of(new MigrationModelColumn("id", DataType.INT, null, null, true)), List.of("id"));
		executor.validateModels(connection(true, "off", "on", queries), List.of(timestamp));
	}

	@Test
	void unverifiedSharedCapabilitiesStayDisabled() {
		var executor = new EdbOracleMigrationModelExecutor(new EdbOracle17());
		var connection = proxy(Connection.class, (p, m, a) -> switch (m.getName()) {
		case "getAutoCommit" -> false;
		case "getMetaData" -> proxy(DatabaseMetaData.class, (mp, mm, ma) -> 17);
		case "isWrapperFor" -> true;
		case "createStatement" -> connection(true, "off", "off", new ArrayList<>()).createStatement();
		default -> throw new AssertionError(m.getName());
		});
		var rebuild = new MigrationModelExecutionSettings(MigrationModelExecutionSettings.Replacement.AUTO, null, true);
		var refused = assertThrows(IllegalArgumentException.class,
				() -> executor.beginRun(connection, List.of(dated()), rebuild));
		assertTrue(refused.getMessage().contains("rebuildStructure"), refused.getMessage());
	}
}
