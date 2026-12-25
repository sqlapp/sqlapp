/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.mariadb;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mariadb.jdbc.MariaDbDataSource;
import org.testcontainers.mariadb.MariaDBContainer;

import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;

/**
 * Row purge through the plan and apply commands on MariaDB 10.5, before ignored
 * indexes, and 11.4: {@code DELETE ... LIMIT ?} on regular and partitioned
 * tables, the refusal of referenced tables and the protection of rows that a
 * concurrent transaction changes. See
 * {@code docs/gradle-plugin/row-purge.md}.
 */
class MariadbRowPurgeDockerTest {

	@TempDir
	Path directory;

	@ParameterizedTest
	@ValueSource(strings = { "mariadb:10.5", "mariadb:11.4" })
	void deletesInBatchesRefusesReferencedTablesAndKeepsConcurrentlyChangedRows(String image) throws Exception {
		try (MariaDBContainer container = new MariaDBContainer(image).withUrlParam("sslMode", "disable")) {
			container.start();
			MariaDbDataSource dataSource = new MariaDbDataSource();
			dataSource.setUrl(container.getJdbcUrl());
			dataSource.setUser(container.getUsername());
			dataSource.setPassword(container.getPassword());
			RowPurgeDockerScenarios db = new RowPurgeDockerScenarios(dataSource,
					Files.createTempDirectory(directory, "mariadb"), false);

			db.execute("CREATE TABLE purge_1 (id bigint PRIMARY KEY, created_at datetime NOT NULL, "
					+ "status varchar(10) NOT NULL, INDEX purge_1_created (created_at))");
			db.insertRows("purge_1");
			db.assertApprovedBatches("purge_1", "purge_1", "LIMIT ?");

			db.execute("CREATE TABLE purge_2 (id bigint NOT NULL, created_at datetime NOT NULL, "
					+ "status varchar(10) NOT NULL, PRIMARY KEY (id, created_at), INDEX purge_2_created (created_at)) "
					+ "PARTITION BY RANGE COLUMNS (created_at) (PARTITION p2020 VALUES LESS THAN ('2021-01-01'), "
					+ "PARTITION pmax VALUES LESS THAN (MAXVALUE))");
			db.insertRows("purge_2");
			db.assertFilteredDelete("purge_2", "purge_2");

			db.execute(
					"CREATE TABLE purge_3 (id bigint PRIMARY KEY, created_at datetime NOT NULL, "
							+ "status varchar(10) NOT NULL, INDEX purge_3_created (created_at))",
					"CREATE TABLE purge_3_child (id bigint PRIMARY KEY, parent_id bigint, "
							+ "FOREIGN KEY (parent_id) REFERENCES purge_3 (id))");
			db.insertRows("purge_3");
			db.assertRefused("purge_3", "purge_3", "", RowPurgePlanIssue.Code.REFERENCED_BY_FOREIGN_KEY);

			int[] tables = { 3 };
			db.assertConcurrentUpdatesKeepTheRows(() -> {
				String table = "purge_" + ++tables[0];
				db.execute("CREATE TABLE " + table + " (id bigint PRIMARY KEY, created_at datetime NOT NULL, "
						+ "status varchar(10) NOT NULL, INDEX " + table + "_created (created_at))");
				db.insertRows(table);
				return table;
			}, table -> table);
		}
	}
}
