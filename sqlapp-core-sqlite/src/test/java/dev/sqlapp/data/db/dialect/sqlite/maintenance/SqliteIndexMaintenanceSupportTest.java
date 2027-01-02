/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlite.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.maintenance.index.IndexApplier;
import dev.sqlapp.data.db.maintenance.index.IndexApplyOptions;
import dev.sqlapp.data.db.maintenance.index.IndexItemResult;
import dev.sqlapp.data.db.maintenance.index.IndexMaintenance;
import dev.sqlapp.data.db.maintenance.index.IndexPlanItem;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;
import dev.sqlapp.data.db.maintenance.index.IndexPolicyResult;
import dev.sqlapp.data.db.maintenance.index.IndexRunRecorder;

class SqliteIndexMaintenanceSupportTest {

	@TempDir
	Path directory;
	private Connection connection;
	private Dialect dialect;

	@BeforeEach
	void open() throws SQLException {
		connection = DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("main.db"));
		dialect = DialectResolver.getInstance().getDialect(connection);
		execute("ATTACH DATABASE '" + directory.resolve("other.db") + "' AS \"o t\"");
		for (String schema : new String[] { "main", "\"o t\"" }) {
			execute("CREATE TABLE " + schema + ".\"T 1\" (ID INTEGER PRIMARY KEY, A TEXT UNIQUE, B TEXT)",
					"CREATE INDEX " + schema + ".\"I\"\"B\" ON \"T 1\" (B)",
					"CREATE TABLE " + schema + ".W (K TEXT PRIMARY KEY, V TEXT) WITHOUT ROWID",
					"WITH RECURSIVE N(X) AS (SELECT 1 UNION ALL SELECT X + 1 FROM N WHERE X < 20000) INSERT INTO " + schema
							+ ".\"T 1\" SELECT X, hex(randomblob(20)), hex(randomblob(20)) FROM N");
		}
		execute("DELETE FROM main.\"T 1\" WHERE ID % 2 = 0");
	}

	@AfterEach
	void close() throws SQLException {
		connection.close();
	}

	@Test
	void rebuildsOnlyTheIndexesWithUnusedSpaceWhenOfflineIsAllowed() throws SQLException {
		IndexPolicy policy = offline();
		IndexPolicyResult plan = plan(policy);
		assertEquals(Set.of("main.T 1.I\"B", "main.T 1.sqlite_autoindex_T 1_1"), targets(plan.changes()));
		assertEquals(4, plan.items().size(), "the key of a WITHOUT ROWID table is not an index");
		assertTrue(plan.changes().stream().allMatch(i -> i.measurement().fragmentation() > 40));

		assertEquals(Set.of(IndexItemResult.Status.NOT_ALLOWED), statuses(policy, false));
		assertEquals(2, plan(policy).changes().size());
		assertEquals(Set.of(IndexItemResult.Status.APPLIED), statuses(policy, true));
		assertEquals(Set.of(), targets(plan(policy).changes()));
		assertTrue(plan(policy).items().stream().allMatch(i -> i.measurement().fragmentation() < 15));
	}

	/** REINDEX blocks every writer, so the default policy never runs it. */
	@Test
	void theDefaultPolicySkipsTheRebuildAndSaysWhy() throws SQLException {
		IndexPolicyResult plan = plan(new IndexPolicy("p", List.of(), List.of(), 10, 10, 30, null, null, null));
		assertEquals(Set.of(), targets(plan.changes()));
		assertEquals(2, plan.items().stream().filter(i -> i.action() == IndexPlanItem.Action.SKIPPED)
				.filter(i -> i.reasons().toString().contains("no online rebuild")).count());
	}

	/** Without dbstat the thresholds cannot be used, but an explicit rebuild can. */
	@Test
	void rebuildsExplicitTablesWithoutStatistics() throws SQLException {
		Connection without = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { Connection.class }, (self, method, args) -> {
					Object result = method.invoke(connection, args);
					return !method.getName().equals("createStatement") ? result
							: Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { java.sql.Statement.class },
									(s, m, a) -> m.invoke(result, a == null || !(a[0] instanceof String sql) ? a
											: new Object[] { sql.replace("'dbstat'", "'missing'") }));
				});
		IndexPolicyResult plan = IndexMaintenance.plan(without, dialect, List.of(offline())).results().getFirst();
		assertTrue(plan.items().stream().allMatch(i -> i.action() == IndexPlanItem.Action.EXCLUDED), plan.toString());
		IndexPolicy rebuild = new IndexPolicy("p", List.of("main.T 1"), List.of(), IndexPolicy.DEFAULT_MIN_PAGE_COUNT,
				IndexPolicy.DEFAULT_REORGANIZE_FROM, IndexPolicy.DEFAULT_REBUILD_FROM, null,
				new IndexPolicy.Rebuild(IndexPolicy.Online.OFF, null, null, null, false, null), null,
				IndexPolicy.Strategy.REBUILD);
		plan = IndexMaintenance.plan(without, dialect, List.of(rebuild)).results().getFirst();
		assertEquals(2, plan.changes().size(), plan.toString());
	}

	@Test
	void reportsTheLockOfAnotherWriter() throws SQLException {
		try (Connection other = DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("main.db"));
				var statement = other.createStatement()) {
			statement.execute("BEGIN IMMEDIATE");
			assertEquals(Set.of(IndexItemResult.Status.FAILED), statuses(offline(), true).stream()
					.map(s -> s.isFailure() ? IndexItemResult.Status.FAILED : s).collect(Collectors.toSet()));
			statement.execute("ROLLBACK");
		}
	}

	private static IndexPolicy offline() {
		return new IndexPolicy("p", List.of(), List.of(), 10, 10, 30, null,
				new IndexPolicy.Rebuild(IndexPolicy.Online.OFF, null, null, null, false, null), null);
	}

	private IndexPolicyResult plan(IndexPolicy policy) throws SQLException {
		return IndexMaintenance.plan(connection, dialect, List.of(policy)).results().getFirst();
	}

	private Set<IndexItemResult.Status> statuses(IndexPolicy policy, boolean allowOffline) throws SQLException {
		var recorder = (IndexRunRecorder) Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { IndexRunRecorder.class }, (self, method, args) -> null);
		return new IndexApplier().apply(connection, dialect, List.of(policy),
				new IndexApplyOptions(null, Duration.ofMillis(200), null, allowOffline, null, null), recorder).results()
				.stream().filter(r -> r.item() != null && r.item().action() != IndexPlanItem.Action.NONE
						&& r.item().action() != IndexPlanItem.Action.EXCLUDED
						&& r.status() != IndexItemResult.Status.NO_CHANGE)
				.map(IndexItemResult::status).collect(Collectors.toSet());
	}

	private static Set<String> targets(List<IndexPlanItem> items) {
		return items.stream().map(i -> i.measurement().target()).collect(Collectors.toCollection(TreeSet::new));
	}

	private void execute(String... texts) throws SQLException {
		try (var statement = connection.createStatement()) {
			for (String text : texts) {
				statement.execute(text);
			}
		}
	}
}
