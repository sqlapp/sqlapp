/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.firebird;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.migration.MigrationSnapshotDefinition;
import dev.sqlapp.jdbc.snapshot.MigrationSnapshotExecutionResult;
import dev.sqlapp.jdbc.snapshot.SetBasedMigrationSnapshotResolver;

/** The SCD2 snapshot on disposable Firebird servers, with the table model that the reader returns. */
class FirebirdSnapshotDockerTest {
	private static final Instant FIRST = Instant.parse("2026-01-01T00:00:00Z");

	@ParameterizedTest
	@ValueSource(strings = { "v3.0", "v4.0", "v5.0" })
	@Timeout(value = 4, unit = TimeUnit.MINUTES, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
	void keepsHistory(String tag) throws Exception {
		try (var container = new GenericContainer<>("jacobalberty/firebird:" + tag).withEnv("ISC_PASSWORD", "masterkey")
				.withEnv("FIREBIRD_DATABASE", "test.fdb").withExposedPorts(3050).waitingFor(Wait.forListeningPort())) {
			container.start();
			String url = "jdbc:firebirdsql://" + container.getHost() + ":" + container.getMappedPort(3050)
					+ "//firebird/data/test.fdb?encoding=UTF8&enableProtocol=*";
			try (var connection = DriverManager.getConnection(url, "SYSDBA", "masterkey")) {
				String zone = tag.equals("v3.0") ? "" : " WITH TIME ZONE";
				execute(connection, "CREATE DOMAIN amount_d AS NUMERIC(12, 2)");
				execute(connection, "CREATE TABLE \"History 表\" (\"Id\" INT NOT NULL, code VARCHAR(10) CHARACTER SET UTF8 NOT NULL, "
						+ "name VARCHAR(40) CHARACTER SET UTF8 COLLATE UNICODE_CI, amount amount_d, memo BLOB SUB_TYPE TEXT, "
						+ "valid_from TIMESTAMP" + zone + " NOT NULL, valid_to TIMESTAMP" + zone + ", is_current BOOLEAN)");
				history(connection);
			}
		}
	}

	private static void history(Connection connection) throws SQLException {
		var dialect = DialectResolver.getInstance().getDialect(connection);
		var reader = dialect.getCatalogReader().getSchemaReader().getTableReader();
		reader.setObjectName("History 表");
		Table table = reader.getAllFull(connection).get(0);
		var definition = new MigrationSnapshotDefinition("h", "History 表", List.of("Id", "CODE"),
				List.of("NAME", "AMOUNT", "MEMO"), "VALID_FROM", "VALID_TO", "IS_CURRENT", true);
		var executor = SetBasedMigrationSnapshotResolver.resolve(dialect);
		Instant second = FIRST.plusSeconds(3600);

		var original = List.of(row(1, "田中", "1.50", "a"), row(2, "missing", "2", null), row(3, null, null, null));
		assertEquals(new MigrationSnapshotExecutionResult(0, 3, 0),
				executor.execute(connection, table, definition, FIRST, original, 2));
		assertTrue(connection.getAutoCommit());
		assertEquals(new MigrationSnapshotExecutionResult(0, 0, 3),
				executor.execute(connection, table, definition, second, original, 2));

		// The stage needs a commit of its own, so a caller transaction is refused
		connection.setAutoCommit(false);
		assertThrows(SQLException.class,
				() -> executor.execute(connection, table, definition, second, original, 2));
		connection.rollback();
		connection.setAutoCommit(true);

		// A failure changes nothing and drops the stage
		var changed = List.of(row(1, "鈴木", "1.50", "a"), row(3, null, null, "b"), row(4, "new", "4", null));
		assertThrows(SQLException.class, () -> executor.execute(connection, table, definition, second,
				List.of(changed.get(0), changed.get(0)), 1));
		assertThrows(IllegalStateException.class,
				() -> executor.execute(connection, table, definition, second, changed, 1, () -> {
					throw new IllegalStateException("stop");
				}));
		assertEquals(3, number(connection, "SELECT COUNT(*) FROM \"History 表\" WHERE valid_to IS NULL AND is_current"));
		assertEquals(3, number(connection, "SELECT COUNT(*) FROM \"History 表\""));
		assertThrows(SQLException.class, () -> executor.execute(connection, table, definition, FIRST, changed, 1));

		assertEquals(new MigrationSnapshotExecutionResult(3, 3, 0),
				executor.execute(connection, table, definition, second, changed, 1));
		assertEquals(6, number(connection, "SELECT COUNT(*) FROM \"History 表\""));
		assertEquals(1, number(connection, "SELECT COUNT(*) FROM \"History 表\" h WHERE h.\"Id\" = 1 AND h.name = '鈴木' "
				+ "AND h.amount = 1.50 AND h.valid_to IS NULL AND h.is_current"));
		assertEquals(1, number(connection, "SELECT COUNT(*) FROM \"History 表\" o JOIN \"History 表\" n "
				+ "ON n.\"Id\" = o.\"Id\" AND n.valid_from = o.valid_to WHERE o.\"Id\" = 1 AND NOT o.is_current"));
		assertEquals(0, number(connection,
				"SELECT COUNT(*) FROM RDB$RELATIONS WHERE RDB$RELATION_NAME STARTING WITH 'SQLAPP'"));
	}

	private static Map<String, Object> row(int id, String name, String amount, String memo) {
		Map<String, Object> row = new HashMap<>();
		row.put("Id", id);
		row.put("CODE", "C" + id);
		row.put("NAME", name);
		row.put("AMOUNT", amount == null ? null : new java.math.BigDecimal(amount));
		row.put("MEMO", memo);
		return Collections.unmodifiableMap(row);
	}

	private static void execute(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}

	private static int number(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
			rows.next();
			return rows.getInt(1);
		}
	}
}
