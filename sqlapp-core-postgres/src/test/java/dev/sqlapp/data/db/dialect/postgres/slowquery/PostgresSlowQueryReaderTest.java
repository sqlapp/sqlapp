/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.slowquery;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.dialect.postgres.DialectHolder;
import dev.sqlapp.data.db.dialect.postgres.Postgres150;
import dev.sqlapp.data.db.dialect.postgres.slowquery.PostgresSlowQueryReader.ExtensionCapabilities;
import dev.sqlapp.data.db.dialect.postgres.slowquery.PostgresSlowQueryReader.ExtensionMetadata;
import dev.sqlapp.data.db.dialect.postgres.slowquery.PostgresSlowQueryReader.RawRow;
import dev.sqlapp.data.db.dialect.postgres.slowquery.PostgresSlowQueryReader.StatsInfo;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.slowquery.SlowQueryAggregation;
import dev.sqlapp.data.db.slowquery.SlowQueryException;
import dev.sqlapp.data.db.slowquery.SlowQueryReadOptions;
import dev.sqlapp.data.db.slowquery.SlowQueryReport;
import dev.sqlapp.data.db.slowquery.SlowQuerySource;
import dev.sqlapp.data.db.slowquery.SlowQueryStatement;
import dev.sqlapp.data.db.slowquery.StatementTextMode;
import dev.sqlapp.data.db.slowquery.StatementTextStatus;

class PostgresSlowQueryReaderTest {

	@Test
	void dialectEnablementBoundariesAndDerivedDialectIsolation() {
		assertNull(DialectResolver.getInstance().getDialect("PostgreSQL", 9, 6, 0).createSlowQueryReader());
		for (int major : List.of(10, 11, 12, 13, 14, 15, 16, 17, 18)) {
			Dialect d = DialectResolver.getInstance().getDialect("PostgreSQL", major, 0, 0);
			assertNotNull(d.createSlowQueryReader(), "PostgreSQL " + major);
		}
		// Derived dialect subclassing Postgres150 must NOT inherit slow query support
		Postgres150 derived = new Postgres150(() -> null) {
			private static final long serialVersionUID = 1L;
		};
		assertNull(derived.createSlowQueryReader());
	}

	@Test
	void selectsColumnsByExtensionVersionNotServerVersion() {
		PostgresSlowQueryReader reader = new PostgresSlowQueryReader(DialectHolder.postgreSQL170);

		ExtensionCapabilities v17 = ExtensionCapabilities.fromVersion("1.7");
		String q17 = reader.buildStatementsQuery("ext schema", v17);
		assertTrue(q17.contains("s.total_time"));
		assertFalse(q17.contains("s.total_exec_time"));
		assertFalse(q17.contains("s.toplevel"));
		assertFalse(q17.contains("s.stats_since"));
		assertTrue(q17.contains("\"ext schema\".pg_stat_statements"));

		ExtensionCapabilities v18 = ExtensionCapabilities.fromVersion("1.8");
		String q18 = reader.buildStatementsQuery("public", v18);
		assertTrue(q18.contains("s.total_exec_time"));
		assertFalse(q18.contains("s.toplevel"));

		ExtensionCapabilities v19 = ExtensionCapabilities.fromVersion("1.9");
		String q19 = reader.buildStatementsQuery("public", v19);
		assertTrue(q19.contains("s.total_exec_time"));
		assertTrue(q19.contains("s.toplevel"));
		assertFalse(q19.contains("s.stats_since"));

		ExtensionCapabilities v111 = ExtensionCapabilities.fromVersion("1.11");
		String q111 = reader.buildStatementsQuery("public", v111);
		assertTrue(q111.contains("s.stats_since"));
	}

	@Test
	void aggregatesUsersSeparatesHiddenRowsAndCalculatesTopLevelShare() {
		Instant now = Instant.parse("2026-12-26T00:00:00Z");
		Instant reset = Instant.parse("2026-12-25T00:00:00Z");
		ExtensionMetadata meta = new ExtensionMetadata("1.11", "public", "all", 8192, "17.2", now);
		ExtensionCapabilities caps = ExtensionCapabilities.fromVersion("1.11");
		StatsInfo info = new StatsInfo(3L, reset);

		List<RawRow> rows = List.of(
				// Same queryid across two users -> summed
				new RawRow(100L, "SELECT * FROM orders WHERE id = 123", 10, 500.0, 80.0, 200, true, reset),
				new RawRow(100L, "SELECT * FROM orders WHERE id = 456", 5, 100.0, 30.0, 100, true, reset.plusSeconds(60)),
				// Nested statement (should not inflate top-level total)
				new RawRow(200L, "SELECT * FROM items WHERE k = 'secret'", 20, 200.0, 20.0, 50, false, reset),
				// Hidden row (other user without pg_read_all_stats): queryid == null
				new RawRow(null, "<insufficient privilege>", 4, 400.0, 150.0, 80, true, reset),
				// Discarded text
				new RawRow(300L, null, 2, 50.0, 30.0, 10, true, reset),
				// Unmaskable backslash in standard string
				new RawRow(400L, "SELECT 'secret\\value'", 1, 10.0, 10.0, 5, true, reset));

		SlowQueryReport report = PostgresSlowQueryReader.buildReport("PostgreSQL", meta, caps, info,
				new DatabaseIdentity("sys", "16384", "app"), rows, SlowQueryReadOptions.defaults());

		assertEquals(SlowQuerySource.PG_STAT_STATEMENTS, report.source());
		assertEquals(SlowQueryAggregation.CUMULATIVE, report.aggregation());
		assertEquals(reset, report.periodStart());
		assertEquals(now, report.periodEnd());
		assertFalse(report.complete());
		assertTrue(report.incompleteReasons().stream().anyMatch(s -> s.contains("pg_read_all_stats")));
		assertTrue(report.incompleteReasons().stream().anyMatch(s -> s.contains("dealloc=3")));

		// Hidden row is never in statements
		assertEquals(4, report.statements().size());
		assertNotNull(report.hiddenStatements());
		assertEquals(1, report.hiddenStatements().count());
		assertEquals(400.0, report.hiddenStatements().totalTimeMs(), 0.001);

		// Top-level total = 600 (id 100) + 50 (id 300) + 10 (id 400) + 400 (hidden) = 1060
		assertEquals(1060.0, report.totalMeasuredTimeMs(), 0.001);
		assertEquals(400.0 / 1060.0, report.hiddenStatements().shareOfTotalTime(), 0.0001);

		SlowQueryStatement top = report.statements().getFirst();
		assertEquals("100", top.identifier());
		assertEquals(15, top.executions());
		assertEquals(600.0, top.totalTimeMs(), 0.001);
		assertEquals(40.0, top.meanTimeMs(), 0.001);
		assertEquals(80.0, top.maxTimeMs(), 0.001);
		assertEquals(300L, top.totalLogicalReads());
		assertEquals(StatementTextStatus.SHOWN, top.textStatus());
		assertFalse(top.maskedText().contains("123"));
		assertFalse(top.maskedText().contains("456"));

		SlowQueryStatement discarded = report.statements().stream().filter(s -> s.identifier().equals("300")).findFirst()
				.orElseThrow();
		assertEquals(StatementTextStatus.DISCARDED, discarded.textStatus());
		assertNull(discarded.maskedText());

		SlowQueryStatement unmasked = report.statements().stream().filter(s -> s.identifier().equals("400")).findFirst()
				.orElseThrow();
		assertEquals(StatementTextStatus.NOT_MASKABLE, unmasked.textStatus());
		assertNull(unmasked.maskedText());
	}

	@Test
	void omitsTotalShareBeforePg14WhenTrackIsAll() {
		Instant now = Instant.parse("2026-12-26T00:00:00Z");
		ExtensionMetadata meta = new ExtensionMetadata("1.8", "public", "all", 8192, "13.15", now);
		ExtensionCapabilities caps = ExtensionCapabilities.fromVersion("1.8");
		List<RawRow> rows = List.of(new RawRow(1L, "SELECT 1", 10, 100.0, 20.0, 10, null, null));

		SlowQueryReport report = PostgresSlowQueryReader.buildReport("PostgreSQL", meta, caps, new StatsInfo(null, null),
				DatabaseIdentity.UNKNOWN, rows, SlowQueryReadOptions.defaults());
		assertNull(report.totalMeasuredTimeMs());
		assertNull(report.periodStart());
		assertTrue(report.complete());
	}

	@Test
	void marksReportIncompleteWhenStatsInfoViewCannotBeRead() {
		Instant now = Instant.parse("2026-12-26T00:00:00Z");
		ExtensionMetadata meta = new ExtensionMetadata("1.11", "public", "top", 8192, "17.2", now);
		ExtensionCapabilities caps = ExtensionCapabilities.fromVersion("1.11");
		List<RawRow> rows = List.of(new RawRow(1L, "SELECT 1", 10, 100.0, 20.0, 10, true, null));

		SlowQueryReport report = PostgresSlowQueryReader.buildReport("PostgreSQL", meta, caps, new StatsInfo(null, null, true),
				DatabaseIdentity.UNKNOWN, rows, SlowQueryReadOptions.defaults());
		assertFalse(report.complete());
		assertTrue(report.incompleteReasons().stream().anyMatch(s -> s.contains("pg_stat_statements_info")));
	}

	@Test
	void rejectsWindowOptionForCumulativeSource() {
		PostgresSlowQueryReader reader = new PostgresSlowQueryReader(DialectHolder.postgreSQL170);
		SlowQueryReadOptions opts = new SlowQueryReadOptions(Duration.ofHours(1), 100, StatementTextMode.MASKED,
				Duration.ofSeconds(30));
		assertThrows(SlowQueryException.class, () -> reader.read(new DummyConnection(), opts));
	}

	private static final class DummyConnection implements java.sql.Connection {
		@Override public java.sql.Statement createStatement() { throw new UnsupportedOperationException(); }
		@Override public java.sql.PreparedStatement prepareStatement(String sql) { throw new UnsupportedOperationException(); }
		@Override public java.sql.CallableStatement prepareCall(String sql) { throw new UnsupportedOperationException(); }
		@Override public String nativeSQL(String sql) { throw new UnsupportedOperationException(); }
		@Override public void setAutoCommit(boolean autoCommit) {}
		@Override public boolean getAutoCommit() { return true; }
		@Override public void commit() {}
		@Override public void rollback() {}
		@Override public void close() {}
		@Override public boolean isClosed() { return false; }
		@Override public java.sql.DatabaseMetaData getMetaData() { throw new UnsupportedOperationException(); }
		@Override public void setReadOnly(boolean readOnly) {}
		@Override public boolean isReadOnly() { return true; }
		@Override public void setCatalog(String catalog) {}
		@Override public String getCatalog() { return null; }
		@Override public void setTransactionIsolation(int level) {}
		@Override public int getTransactionIsolation() { return 0; }
		@Override public java.sql.SQLWarning getWarnings() { return null; }
		@Override public void clearWarnings() {}
		@Override public java.sql.Statement createStatement(int a, int b) { throw new UnsupportedOperationException(); }
		@Override public java.sql.PreparedStatement prepareStatement(String sql, int a, int b) { throw new UnsupportedOperationException(); }
		@Override public java.sql.CallableStatement prepareCall(String sql, int a, int b) { throw new UnsupportedOperationException(); }
		@Override public java.util.Map<String, Class<?>> getTypeMap() { return java.util.Map.of(); }
		@Override public void setTypeMap(java.util.Map<String, Class<?>> map) {}
		@Override public void setHoldability(int holdability) {}
		@Override public int getHoldability() { return 0; }
		@Override public java.sql.Savepoint setSavepoint() { throw new UnsupportedOperationException(); }
		@Override public java.sql.Savepoint setSavepoint(String name) { throw new UnsupportedOperationException(); }
		@Override public void rollback(java.sql.Savepoint savepoint) {}
		@Override public void releaseSavepoint(java.sql.Savepoint savepoint) {}
		@Override public java.sql.Statement createStatement(int a, int b, int c) { throw new UnsupportedOperationException(); }
		@Override public java.sql.PreparedStatement prepareStatement(String sql, int a, int b, int c) { throw new UnsupportedOperationException(); }
		@Override public java.sql.CallableStatement prepareCall(String sql, int a, int b, int c) { throw new UnsupportedOperationException(); }
		@Override public java.sql.PreparedStatement prepareStatement(String sql, int autoGeneratedKeys) { throw new UnsupportedOperationException(); }
		@Override public java.sql.PreparedStatement prepareStatement(String sql, int[] columnIndexes) { throw new UnsupportedOperationException(); }
		@Override public java.sql.PreparedStatement prepareStatement(String sql, String[] columnNames) { throw new UnsupportedOperationException(); }
		@Override public java.sql.Clob createClob() { throw new UnsupportedOperationException(); }
		@Override public java.sql.Blob createBlob() { throw new UnsupportedOperationException(); }
		@Override public java.sql.NClob createNClob() { throw new UnsupportedOperationException(); }
		@Override public java.sql.SQLXML createSQLXML() { throw new UnsupportedOperationException(); }
		@Override public boolean isValid(int timeout) { return true; }
		@Override public void setClientInfo(String name, String value) {}
		@Override public void setClientInfo(java.util.Properties properties) {}
		@Override public String getClientInfo(String name) { return null; }
		@Override public java.util.Properties getClientInfo() { return new java.util.Properties(); }
		@Override public java.sql.Array createArrayOf(String typeName, Object[] elements) { throw new UnsupportedOperationException(); }
		@Override public java.sql.Struct createStruct(String typeName, Object[] attributes) { throw new UnsupportedOperationException(); }
		@Override public void setSchema(String schema) {}
		@Override public String getSchema() { return null; }
		@Override public void abort(java.util.concurrent.Executor executor) {}
		@Override public void setNetworkTimeout(java.util.concurrent.Executor executor, int milliseconds) {}
		@Override public int getNetworkTimeout() { return 0; }
		@Override public <T> T unwrap(Class<T> iface) { throw new UnsupportedOperationException(); }
		@Override public boolean isWrapperFor(Class<?> iface) { return false; }
	}
}
