/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.db2;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.dialect.test.ReusableTestcontainers;
import dev.sqlapp.data.db.dialect.test.RowPurgeDockerScenarios;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;

/**
 * Row purge through the plan and apply commands on Db2 LUW 11.5 and 12.1:
 * {@code DELETE ... FETCH FIRST CAST(? AS INTEGER) ROWS ONLY} on regular and
 * range-partitioned tables, the refusal of referenced tables, the protection of
 * rows that a concurrent transaction changes, inspection query counts, the
 * statement timeout and restricting and cascading foreign keys. See
 * {@code docs/gradle-plugin/row-purge.md}.
 */
class Db2RowPurgeDockerTest {

	@TempDir
	Path directory;

	@ParameterizedTest
	@ValueSource(strings = { "icr.io/db2_community/db2:11.5.8.0", "icr.io/db2_community/db2:12.1.5.0" })
	void deletesInBatchesRefusesReferencedTablesAndKeepsConcurrentlyChangedRows(String image) throws Exception {
		SqlReadyDb2Container container = new SqlReadyDb2Container(image);
		container.start();
		try {
			String schema = container.getUsername().toUpperCase(Locale.ROOT);
			String prefix = "RP" + System.nanoTime() % 1_000_000L;
			RowPurgeDockerScenarios db = new RowPurgeDockerScenarios(
					RowPurgeDockerScenarios.dataSource(() -> container.createConnection("")),
					Files.createTempDirectory(directory, "db2"), true);

			String regular = schema + "." + prefix + "_R";
			db.execute(
					"CREATE TABLE " + regular + " (id BIGINT NOT NULL PRIMARY KEY, created_at TIMESTAMP NOT NULL, "
							+ "status VARCHAR(10) NOT NULL)",
					"CREATE INDEX " + regular + "_C ON " + regular + " (created_at)");
			db.insertRows(regular);
			db.assertApprovedBatches(regular, regular, "FETCH FIRST CAST(? AS INTEGER) ROWS ONLY");

			String partitioned = schema + "." + prefix + "_P";
			db.execute("CREATE TABLE " + partitioned + " (id BIGINT NOT NULL, created_at TIMESTAMP NOT NULL, "
					+ "status VARCHAR(10) NOT NULL, PRIMARY KEY (id, created_at)) PARTITION BY RANGE (created_at) "
					+ "(STARTING ('2019-01-01') ENDING ('2021-01-01') EXCLUSIVE, "
					+ "STARTING ('2021-01-01') ENDING ('2100-01-01') EXCLUSIVE)",
					"CREATE INDEX " + partitioned + "_C ON " + partitioned + " (created_at)");
			db.insertRows(partitioned);
			db.assertFilteredDelete(partitioned, partitioned);

			String parent = schema + "." + prefix + "_F";
			db.execute(
					"CREATE TABLE " + parent + " (id BIGINT NOT NULL PRIMARY KEY, created_at TIMESTAMP NOT NULL, "
							+ "status VARCHAR(10) NOT NULL)",
					"CREATE INDEX " + parent + "_C ON " + parent + " (created_at)", "CREATE TABLE " + parent
							+ "_K (id BIGINT NOT NULL PRIMARY KEY, parent_id BIGINT REFERENCES " + parent + " (id))");
			db.insertRows(parent);
			db.assertRefused(parent, parent, "", RowPurgePlanIssue.Code.REFERENCED_BY_FOREIGN_KEY);

			int[] tables = { 0 };
			db.assertConcurrentUpdatesKeepTheRows(() -> {
				String table = schema + "." + prefix + "_U" + ++tables[0];
				db.execute("CREATE TABLE " + table + " (id BIGINT NOT NULL PRIMARY KEY, created_at TIMESTAMP NOT NULL, "
						+ "status VARCHAR(10) NOT NULL)", "CREATE INDEX " + table + "_C ON " + table + " (created_at)");
				db.insertRows(table);
				return table;
			}, table -> table);

			List<String> names = List.of(prefix + "_Q1", prefix + "_Q2", prefix + "_Q3");
			for (String name : names) {
				regular(db, schema + "." + name);
			}
			db.assertInspectionQueriesDoNotGrowPerTable(schema, names);
			db.assertStatementTimeoutStopsTheBatch(schema + "." + names.getFirst(), schema + "." + names.getFirst());

			String restricted = schema + "." + prefix + "_X";
			regular(db, restricted);
			db.execute("CREATE TABLE " + restricted + "_K (id BIGINT NOT NULL PRIMARY KEY, parent_id BIGINT REFERENCES "
					+ restricted + " (id))");
			db.assertRestrictedReferenceFailsTheBatch(restricted, restricted, restricted + "_K");

			String cascading = schema + "." + prefix + "_Y";
			regular(db, cascading);
			db.execute("CREATE TABLE " + cascading + "_K (id BIGINT NOT NULL PRIMARY KEY, parent_id BIGINT REFERENCES "
					+ cascading + " (id) ON DELETE CASCADE)");
			db.assertCascadeDeletesTheChildren(cascading, cascading, cascading + "_K");

			String contended = schema + "." + prefix + "_L";
			regular(db, contended);
			db.assertConcurrentRunIsDeferred(contended, contended);

			String triggered = schema + "." + prefix + "_T";
			regular(db, triggered);
			db.execute("CREATE TABLE " + triggered + "_A (id BIGINT)", "CREATE TRIGGER " + triggered + "_D AFTER DELETE ON "
					+ triggered + " REFERENCING OLD AS O FOR EACH ROW INSERT INTO " + triggered + "_A (id) VALUES (O.id)");
			db.assertTriggerEffectsAreOutsideTheCounts(triggered, triggered, triggered + "_A");
		} finally {
			if (!ReusableTestcontainers.isReuseEnabled()) {
				container.stop();
			}
		}
	}

	/** A table {@code table} with the rows of the scenarios. */
	private static void regular(RowPurgeDockerScenarios db, String table) throws Exception {
		db.execute("CREATE TABLE " + table + " (id BIGINT NOT NULL PRIMARY KEY, created_at TIMESTAMP NOT NULL, "
				+ "status VARCHAR(10) NOT NULL)", "CREATE INDEX " + table + "_C ON " + table + " (created_at)");
		db.insertRows(table);
	}
}
