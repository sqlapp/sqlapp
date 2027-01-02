/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.migration.transfer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Map;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.zaxxer.hikari.HikariDataSource;

import dev.sqlapp.jdbc.bulk.GeneratedKeyCounters;

/** A sequence that a column DEFAULT uses, copied between two DuckDB files. */
class TransferDuckDbSequenceTest {
	@TempDir
	Path directory;

	@Test
	void createsTheSequenceAndRaisesItPastTheCopiedKeys() throws Exception {
		try (var from = database("from.db"); var to = database("to.db")) {
			execute(from, "CREATE SEQUENCE order_seq",
					"CREATE TABLE orders (id BIGINT PRIMARY KEY DEFAULT nextval('order_seq'), txt VARCHAR)",
					"INSERT INTO orders(txt) VALUES ('a'), ('b')", "INSERT INTO orders VALUES (40, 'c')");
			Path job = Files.writeString(directory.resolve("job.yaml"),
					"formatVersion: 1\nsource: from\ntarget: to\nschemaMode: CREATE_MISSING\ntables: [orders]\n");
			Map<String, DataSource> bindings = Map.of("from", from, "to", to);
			var service = new TransferJobExecutionService();
			var outcome = service.execute(service.review(job, bindings, directory), bindings);
			assertTrue(outcome.generatedKeyCounters().stream()
					.anyMatch(result -> result.action() == GeneratedKeyCounters.Action.RESTARTED),
					outcome.generatedKeyCounters().toString());
			execute(to, "INSERT INTO orders(txt) VALUES ('d')");
			try (var connection = to.getConnection();
					var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT id FROM orders WHERE txt = 'd'")) {
				assertTrue(rows.next());
				assertEquals(41, rows.getLong(1));
			}
		}
	}

	private HikariDataSource database(String file) {
		var database = new HikariDataSource();
		database.setJdbcUrl("jdbc:duckdb:" + directory.resolve(file));
		database.setMinimumIdle(0);
		return database;
	}

	private static void execute(DataSource database, String... texts) throws SQLException {
		try (var connection = database.getConnection(); var statement = connection.createStatement()) {
			for (String text : texts) {
				statement.execute(text);
			}
		}
	}
}
