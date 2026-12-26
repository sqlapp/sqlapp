/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.sqlserver;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.mssqlserver.MSSQLServerContainer;

import com.microsoft.sqlserver.jdbc.SQLServerDataSource;
import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;

/**
 * Row purge on SQL Server 2022 with {@code READ_COMMITTED_SNAPSHOT} off and on:
 * a concurrent transaction that changes an expired row so that it no longer
 * matches (the batch waits for the row lock and keeps the row), inspection query
 * counts, the statement timeout and restricting and cascading foreign keys. See
 * {@link RowPurgeDockerScenarios}.
 */
class SqlServerRowPurgeSafetyDockerTest {

	private static final MSSQLServerContainer DB = ReusableTestcontainers
			.configure(new MSSQLServerContainer("mcr.microsoft.com/mssql/server:2022-latest").acceptLicense());

	@TempDir
	Path directory;

	@BeforeAll
	static void start() {
		ReusableTestcontainers.start(DB);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(DB);
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void keepsConcurrentlyChangedRowsTimesOutAndHandlesForeignKeys(boolean readCommittedSnapshot) throws Exception {
		String database = "ROW_PURGE_RCSI_" + (readCommittedSnapshot ? "ON" : "OFF");
		try (Connection master = DB.createConnection(""); Statement sql = master.createStatement()) {
			sql.execute("IF DB_ID('" + database + "') IS NOT NULL DROP DATABASE " + database);
			sql.execute("CREATE DATABASE " + database);
			sql.execute("ALTER DATABASE " + database + " SET READ_COMMITTED_SNAPSHOT "
					+ (readCommittedSnapshot ? "ON" : "OFF") + " WITH ROLLBACK IMMEDIATE");
		}
		SQLServerDataSource dataSource = new SQLServerDataSource();
		dataSource.setURL(DB.getJdbcUrl() + ";databaseName=" + database);
		dataSource.setUser(DB.getUsername());
		dataSource.setPassword(DB.getPassword());
		RowPurgeDockerScenarios db = new RowPurgeDockerScenarios(dataSource,
				Files.createTempDirectory(directory, database), false);
		int[] tables = { 0 };
		RowPurgeDockerScenarios.TableFactory regular = () -> {
			String table = "dbo.purge_" + ++tables[0];
			db.execute("CREATE TABLE " + table + " (id bigint PRIMARY KEY, created_at datetime2 NOT NULL, "
					+ "status varchar(10) NOT NULL)", "CREATE INDEX purge_" + tables[0] + "_created ON " + table
							+ " (created_at)");
			db.insertRows(table);
			return table;
		};
		db.assertConcurrentUpdatesKeepTheRows(regular, table -> table);

		List<String> names = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			names.add(regular.create().substring("dbo.".length()));
		}
		db.assertInspectionQueriesDoNotGrowPerTable("dbo", names);
		db.assertStatementTimeoutStopsTheBatch("dbo." + names.getFirst(), "dbo." + names.getFirst());

		String restricted = regular.create();
		db.execute("CREATE TABLE " + restricted + "_child (id bigint PRIMARY KEY, parent_id bigint REFERENCES "
				+ restricted + " (id))");
		db.assertRestrictedReferenceFailsTheBatch(restricted, restricted, restricted + "_child");

		String cascading = regular.create();
		db.execute("CREATE TABLE " + cascading + "_child (id bigint PRIMARY KEY, parent_id bigint REFERENCES "
				+ cascading + " (id) ON DELETE CASCADE)");
		db.assertCascadeDeletesTheChildren(cascading, cascading, cascading + "_child");

		String contended = regular.create();
		db.assertConcurrentRunIsDeferred(contended, contended);

		String triggered = regular.create();
		db.execute("CREATE TABLE " + triggered + "_audit (id bigint)", "CREATE TRIGGER " + triggered + "_deleted ON "
				+ triggered + " AFTER DELETE AS INSERT INTO " + triggered + "_audit (id) SELECT id FROM deleted");
		db.assertTriggerEffectsAreOutsideTheCounts(triggered, triggered, triggered + "_audit");
	}
}
