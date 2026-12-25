/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.oracle;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;

/**
 * Row purge through the plan and apply commands on Oracle Database:
 * {@code DELETE ... AND ROWNUM <= ?} on regular and partitioned tables with a
 * {@code DATE} expiry column, the refusal of referenced tables, the protection
 * of rows that a concurrent transaction changes, inspection query counts and
 * restricting and cascading foreign keys. The statement timeout is not tested:
 * against these containers the Oracle JDBC driver cancelled no statement, not
 * even {@code DBMS_SESSION.SLEEP}, so a batch waiting for a row lock kept
 * waiting. A subclass names
 * the database. See {@code docs/gradle-plugin/row-purge.md}.
 */
abstract class AbstractOracleRowPurgeDockerTest {

	private static int tables;

	@TempDir
	Path directory;

	private RowPurgeDockerScenarios db;

	private String schema;

	/** @return the database, which the subclass has started */
	protected abstract DataSource dataSource() throws SQLException;

	/** @return the schema of the user of {@link #dataSource()} */
	protected abstract String schema();

	@BeforeEach
	void scenarios() throws SQLException {
		db = new RowPurgeDockerScenarios(dataSource(), directory, true);
		schema = schema();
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

	private String regular(String... more) throws SQLException {
		String[] definition = new String[2 + more.length];
		definition[0] = "CREATE TABLE %t (id NUMBER(19) PRIMARY KEY, created_at TIMESTAMP NOT NULL, "
				+ "status VARCHAR2(10) NOT NULL)";
		definition[1] = "CREATE INDEX %t_C ON %t (created_at)";
		System.arraycopy(more, 0, definition, 2, more.length);
		return table(definition);
	}

	@Test
	void inspectionQueriesDoNotGrowPerTable() throws Exception {
		db.assertInspectionQueriesDoNotGrowPerTable(schema, List.of(regular(), regular(), regular()));
	}

	@Test
	void aRestrictingForeignKeyFailsTheBatchInEachRun() throws Exception {
		String table = regular("CREATE TABLE %t_K (id NUMBER(19) PRIMARY KEY, parent_id NUMBER(19) REFERENCES %t (id))");
		db.assertRestrictedReferenceFailsTheBatch(table, schema + "." + table, table + "_K");
	}

	@Test
	void aCascadingForeignKeyDeletesTheChildren() throws Exception {
		String table = regular("CREATE TABLE %t_K (id NUMBER(19) PRIMARY KEY, parent_id NUMBER(19) REFERENCES %t (id) "
				+ "ON DELETE CASCADE)");
		db.assertCascadeDeletesTheChildren(table, schema + "." + table, table + "_K");
	}
}
