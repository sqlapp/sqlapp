/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.ResultSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import dev.sqlapp.data.db.dialect.db2.i.Db2IExternalTest.Fixture;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.db.sql.TableLockMode;
import dev.sqlapp.data.schemas.Table;

/** Opt-in only: owns its table/journal; never locks a pre-existing table. */
class Db2ILockExternalTest {
	@ParameterizedTest
	@EnumSource(TableLockMode.class)
	void lockConflictsAndTransactionEndReleasesIt(TableLockMode mode) throws Exception {
		try (var owner = new Fixture(); var contender = new Fixture()) {
			String name = owner.name("L") + " quoted";
			owner.prepareJournal();
			owner.create("TABLE", name, "CREATE TABLE " + owner.qualified(name) + " (ID INTEGER)");
			owner.journal(name);
			System.out.println("Owned lock fixture: " + name + "; mode: " + mode);
			var table = new Table(name).setSchemaName(owner.schema);
			for (var connection : new Connection[] { owner.connection, contender.connection }) {
				// Toolbox defaults to COMMIT/ROLLBACK HOLD, which retains explicit locks.
				connection.setHoldability(ResultSet.CLOSE_CURSORS_AT_COMMIT);
				connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
				connection.setAutoCommit(false);
				connection.commit();
			}
			Throwable failure = null;
			try {
				lock(owner, table, mode);
				System.out.println("Owner acquired " + mode);
				if (mode == TableLockMode.SHARE) {
					lock(contender, table, TableLockMode.SHARE);
					System.out.println("Contender acquired compatible SHARE");
					contender.connection.rollback();
				}
				try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
					var started = new CountDownLatch(1);
					var pending = executor.submit(() -> {
						started.countDown();
						lock(contender, table, TableLockMode.EXCLUSIVE);
						return true;
					});
					try {
						assertTrue(started.await(5, TimeUnit.SECONDS));
						assertThrows(TimeoutException.class, () -> pending.get(1, TimeUnit.SECONDS),
								"The competing exclusive lock must wait while the owner holds its lock");
					} finally {
						if (mode == TableLockMode.SHARE)
							owner.connection.commit();
						else
							owner.connection.rollback();
						System.out.println("Owner released " + mode);
					}
					assertTrue(pending.get(20, TimeUnit.SECONDS));
					System.out.println("Contender acquired EXCLUSIVE after release");
				}
				contender.connection.rollback();
			} catch (Exception | Error e) {
				failure = e;
				throw e;
			} finally {
				SQLException cleanup = null;
				for (var connection : new Connection[] { owner.connection, contender.connection }) {
					try {
						connection.rollback();
						connection.setAutoCommit(true);
					} catch (SQLException e) {
						if (cleanup == null) cleanup = e;
						else cleanup.addSuppressed(e);
					}
				}
				if (cleanup != null) {
					if (failure != null) failure.addSuppressed(cleanup);
					else throw cleanup;
				}
			}
		}
	}

	private static void lock(Fixture fixture, Table table, TableLockMode mode) throws SQLException {
		var registry = fixture.dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		registry.getTableOptions().setLockMode(t -> mode);
		String sql = registry.createSqlRequired(table, SqlType.LOCK).getFirst().getSqlText();
		try (var statement = fixture.connection.createStatement()) {
			statement.execute(sql);
		}
	}
}
