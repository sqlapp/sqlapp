/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.duckdb.bulk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounters;
import dev.sqlapp.jdbc.bulk.GeneratedKeyCounters.Action;

/** Runs on every driver version of {@code duckdbCompatibilityTest}. */
class DuckDbGeneratedKeyCounterTest {

	@Test
	void raisesTheSequenceOfAColumnDefault() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:duckdb:");
				var statement = connection.createStatement()) {
			statement.execute("CREATE SCHEMA \"b c\"");
			statement.execute("CREATE SEQUENCE \"b c\".\"S 1\"");
			statement.execute("CREATE TABLE \"b c\".t(id BIGINT DEFAULT nextval('\"b c\".\"S 1\"'), n INTEGER)");
			statement.execute("INSERT INTO \"b c\".t VALUES (40, 1)");
			final Table table = new Table("t").setSchemaName("b c");
			final var result = GeneratedKeyCounters.synchronize(connection, table, new Column("id"), null, false);
			assertEquals(Action.RESTARTED, result.action());
			assertEquals(BigInteger.valueOf(41), result.next());
			assertEquals(Action.ALREADY_SAFE,
					GeneratedKeyCounters.synchronize(connection, table, new Column("id"), 30L, false).action());
			statement.execute("INSERT INTO \"b c\".t(n) VALUES (2)");
			assertEquals(41, scalar(statement, "SELECT max(id) FROM \"b c\".t"));
			assertEquals(Action.NO_GENERATOR,
					GeneratedKeyCounters.synchronize(connection, table, new Column("n"), null, false).action());
		}
	}

	@Test
	void raisesSequencesInTheirDirectionAndNeverBack() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:duckdb:");
				var statement = connection.createStatement()) {
			statement.execute("CREATE SEQUENCE down INCREMENT BY -1 MINVALUE -100 MAXVALUE 50 START 50");
			statement.execute("CREATE TABLE t(id BIGINT)");
			statement.execute("INSERT INTO t VALUES (20)");
			final var columns = List.of(Map.entry(new Table("t"), new Column("id")));
			assertEquals(Action.RESTARTED, GeneratedKeyCounters
					.synchronizeSequence(connection, null, "down", BigInteger.ONE.negate(), null, columns).action());
			assertEquals(19, scalar(statement, "SELECT nextval('down')"));
			assertEquals(Action.ALREADY_SAFE,
					GeneratedKeyCounters.synchronizeSequence(connection, null, "down", BigInteger.ONE.negate(),
							BigInteger.valueOf(30), columns).action());
			statement.execute("CREATE SEQUENCE tens INCREMENT BY 10");
			assertEquals(Action.RESTARTED, GeneratedKeyCounters
					.synchronizeSequence(connection, "main", "tens", BigInteger.TEN, BigInteger.valueOf(5), List.of())
					.action());
			assertTrue(scalar(statement, "SELECT nextval('tens')") >= 5);
			assertEquals(Action.NO_GENERATOR, GeneratedKeyCounters
					.synchronizeSequence(connection, null, "missing", BigInteger.ONE, BigInteger.TWO, List.of())
					.action());
		}
	}

	@Test
	void rejectsAValueOutsideTheLimits() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:duckdb:");
				var statement = connection.createStatement()) {
			statement.execute("CREATE SEQUENCE small MAXVALUE 10");
			final var error = assertThrows(SQLException.class, () -> GeneratedKeyCounters
					.synchronizeSequence(connection, null, "small", BigInteger.ONE, BigInteger.valueOf(11), List.of()));
			assertTrue(error.getMessage().contains("limits 1 to 10"), error.getMessage());
			assertEquals(1, scalar(statement, "SELECT nextval('small')"));
		}
	}

	private static long scalar(final Statement statement, final String sql) throws SQLException {
		try (var rows = statement.executeQuery(sql)) {
			assertTrue(rows.next());
			return rows.getLong(1);
		}
	}
}
