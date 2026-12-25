/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oracle;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Locale;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.oracle.OracleContainer;

import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import oracle.jdbc.pool.OracleDataSource;

/**
 * Row purge through the plan and apply commands on Oracle Database:
 * {@code DELETE ... AND ROWNUM <= ?} on regular and partitioned tables with a
 * {@code DATE} expiry column, and the refusal of referenced tables. See
 * {@code docs/gradle-plugin/row-purge.md}.
 */
class OracleRowPurgeDockerTest {

	private static final OracleContainer ORACLE = ReusableTestcontainers
			.configure(new OracleContainer(OracleTestEnvironment.image()));

	private static OracleDataSource dataSource;

	private static String schema;

	private static int tables;

	@TempDir
	Path directory;

	private RowPurgeDockerScenarios db;

	@BeforeAll
	static void start() throws SQLException {
		ReusableTestcontainers.start(ORACLE);
		dataSource = new OracleDataSource();
		dataSource.setURL(ORACLE.getJdbcUrl());
		dataSource.setUser(ORACLE.getUsername());
		dataSource.setPassword(ORACLE.getPassword());
		schema = ORACLE.getUsername().toUpperCase(Locale.ROOT);
	}

	@AfterAll
	static void stop() {
		ReusableTestcontainers.stop(ORACLE);
	}

	@BeforeEach
	void scenarios() {
		db = new RowPurgeDockerScenarios(dataSource, directory, true);
	}

	/** A table with a name of its own, also in a reused container. */
	private String table(String... definition) throws SQLException {
		String table = "RP_" + System.nanoTime() % 1_000_000_000L + "_" + ++tables;
		String[] sql = new String[definition.length];
		for (int i = 0; i < sql.length; i++) {
			sql[i] = definition[i].replace("%t", table);
		}
		db.execute(sql);
		db.insertRows(table);
		return table;
	}

	@Test
	void deletesTheApprovedRowsOfADateColumnInBatchesOfRownum() throws Exception {
		String table = table("CREATE TABLE %t (id NUMBER(19) PRIMARY KEY, created_at DATE NOT NULL, "
				+ "status VARCHAR2(10) NOT NULL)", "CREATE INDEX %t_C ON %t (created_at)");
		db.assertApprovedBatches(table, schema + "." + table, "\"CREATED_AT\" < CAST(? AS DATE)");
	}

	@Test
	void deletesFromAPartitionedTable() throws Exception {
		String table = table("CREATE TABLE %t (id NUMBER(19) NOT NULL, created_at TIMESTAMP NOT NULL, "
				+ "status VARCHAR2(10) NOT NULL, CONSTRAINT %t_PK PRIMARY KEY (id, created_at)) "
				+ "PARTITION BY RANGE (created_at) (PARTITION P2020 VALUES LESS THAN (TIMESTAMP '2021-01-01 00:00:00'), "
				+ "PARTITION PMAX VALUES LESS THAN (MAXVALUE))", "CREATE INDEX %t_C ON %t (created_at) LOCAL");
		db.assertFilteredDelete(table, schema + "." + table);
	}

	@Test
	void refusesAReferencedTable() throws Exception {
		String table = table(
				"CREATE TABLE %t (id NUMBER(19) PRIMARY KEY, created_at TIMESTAMP NOT NULL, "
						+ "status VARCHAR2(10) NOT NULL)",
				"CREATE INDEX %t_C ON %t (created_at)",
				"CREATE TABLE %t_K (id NUMBER(19) PRIMARY KEY, parent_id NUMBER(19) REFERENCES %t (id))");
		db.assertRefused(table, schema + "." + table, "", RowPurgePlanIssue.Code.REFERENCED_BY_FOREIGN_KEY);
	}

	@Test
	void aConcurrentUpdateThatEndsTheMatchKeepsTheRow() throws Exception {
		db.assertConcurrentUpdatesKeepTheRows(() -> table("CREATE TABLE %t (id NUMBER(19) PRIMARY KEY, "
				+ "created_at DATE NOT NULL, status VARCHAR2(10) NOT NULL)", "CREATE INDEX %t_C ON %t (created_at)"),
				table -> schema + "." + table);
	}
}
