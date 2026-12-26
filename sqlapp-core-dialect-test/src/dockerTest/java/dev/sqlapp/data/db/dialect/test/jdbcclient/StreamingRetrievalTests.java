/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.stream.Stream;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.client.DbColumn;
import dev.sqlapp.jdbc.client.DbId;
import dev.sqlapp.jdbc.client.DbTable;
import dev.sqlapp.jdbc.client.SchemaDeclaration;
import dev.sqlapp.jdbc.client.SqlappJdbcClient;
import dev.sqlapp.jdbc.client.StreamingProfile;
import dev.sqlapp.jdbc.client.WriteOptions;

/**
 * Streams a result of about 16 MB and measures the heap that stays in use while
 * the stream is open, after the first rows are read. A driver that buffers the
 * whole result keeps roughly the result size; a driver that fetches in
 * fetch-size round trips keeps far less. Profiles that claim bounded buffering
 * must stay under {@link #BOUNDED_LIMIT}; the others are measured and reported.
 * Reading the same rows with {@code list()} is the control of the measurement.
 * The table is created and filled on first use.
 */
interface StreamingRetrievalTests {

	int ROWS = 64_000;
	/** Within the 255 characters of an Informix VARCHAR. */
	int WIDTH = 250;
	int FETCH_SIZE = 500;
	long BOUNDED_LIMIT = 4L << 20;

	@DbTable("JC_STREAM_ROW")
	public record StreamRow(@DbId int id, @DbColumn(length = WIDTH) String payload) {
	}

	DataSource dataSource();

	@Test
	default void largeStreamsKeepDriverBuffersBounded() throws Exception {
		final SqlappJdbcClient client = streamingClient(dataSource());
		final String table = client.dialect().quote("JC_STREAM_ROW");
		fill(client, table);
		final StreamingProfile profile = client.streamingProfile();
		final String sql = "SELECT " + client.dialect().quote("ID") + ", " + client.dialect().quote("PAYLOAD")
				+ " FROM " + table + " ORDER BY " + client.dialect().quote("ID");

		final long baseline = usedHeapAfterGc();
		final long retained;
		int count = 0;
		try (Stream<StreamRow> stream = client.sql(sql).fetchSize(FETCH_SIZE).query(StreamRow.class).stream()) {
			final Iterator<StreamRow> rows = stream.iterator();
			for (; count < 2 * FETCH_SIZE && rows.hasNext(); count++) {
				assertEquals(count, rows.next().id());
			}
			retained = usedHeapAfterGc() - baseline;
			while (rows.hasNext()) {
				assertEquals(count++, rows.next().id());
			}
		}
		assertEquals(ROWS, count);

		final long started = System.nanoTime();
		try (Stream<StreamRow> stream = client.sql(sql).fetchSize(FETCH_SIZE).query(StreamRow.class).stream()) {
			assertEquals(10, stream.limit(10).count());
		}
		final long earlyCloseMillis = (System.nanoTime() - started) / 1_000_000;
		assertEquals(ROWS, client.sql("SELECT * FROM " + table).query(StreamRow.class).count());

		// The control: list() keeps every row, so the measurement must see it.
		final long listBaseline = usedHeapAfterGc();
		List<StreamRow> all = client.sql(sql).fetchSize(FETCH_SIZE).query(StreamRow.class).list();
		final long listRetained = usedHeapAfterGc() - listBaseline;
		assertEquals(ROWS, all.size());
		all = null;

		System.out.printf("STREAMING product=%s mode=%s bounded=%s rows=%d resultMiB=%.1f retainedMiB=%.2f"
				+ " listMiB=%.1f earlyCloseMs=%d%n", client.dialect().getProductName(), profile.mode(),
				profile.boundedBufferingVerified(), ROWS, (double) ROWS * WIDTH / (1 << 20),
				(double) retained / (1 << 20), (double) listRetained / (1 << 20), earlyCloseMillis);
		assertTrue(listRetained > 2 * BOUNDED_LIMIT, () -> "list() kept only " + listRetained
				+ " bytes; the heap measurement cannot tell buffering apart");
		if (profile.boundedBufferingVerified()) {
			assertTrue(retained < BOUNDED_LIMIT, () -> profile.mode() + " kept " + retained
					+ " bytes while streaming; bounded buffering is expected");
		}
	}

	private static long usedHeapAfterGc() throws InterruptedException {
		final Runtime runtime = Runtime.getRuntime();
		long used = Long.MAX_VALUE;
		for (int i = 0; i < 4; i++) {
			System.gc();
			Thread.sleep(50);
			used = Math.min(used, runtime.totalMemory() - runtime.freeMemory());
		}
		return used;
	}

	private static void fill(final SqlappJdbcClient client, final String table) {
		if (client.sql("SELECT * FROM " + table).query(StreamRow.class).count() == ROWS) {
			return;
		}
		client.useTransaction(tx -> tx.sql("DELETE FROM " + table).update());
		final String pad = "x".repeat(WIDTH);
		for (int from = 0; from < ROWS; from += 4_000) {
			final List<StreamRow> rows = new ArrayList<>();
			for (int id = from; id < Math.min(ROWS, from + 4_000); id++) {
				final String head = "row" + id + ":";
				rows.add(new StreamRow(id, head + pad.substring(head.length())));
			}
			client.batchInsert(rows, WriteOptions.defaults().batchSize(1_000));
		}
	}

	private static SqlappJdbcClient streamingClient(final DataSource dataSource) throws SQLException {
		final Catalog catalog;
		try (Connection connection = dataSource.getConnection()) {
			final DatabaseMetaData metadata = connection.getMetaData();
			catalog = (Catalog) SchemaDeclaration.builder().declare(StreamRow.class)
					.database(metadata.getDatabaseProductName(), metadata.getDatabaseMajorVersion(),
							metadata.getDatabaseMinorVersion())
					.nameCase(SchemaDeclaration.NameCase.UPPER).build().compile().candidate();
		}
		final SqlappJdbcClient client = SqlappJdbcClient.builder(dataSource).schema(catalog)
				.register(StreamRow.class).build();
		final var registry = client.dialect().createSqlFactoryRegistry();
		try (Connection connection = dataSource.getConnection()) {
			for (final Table table : catalog.getSchemas().get(0).getTables()) {
				if (exists(connection, client.dialect().quote(table.getName()))) {
					continue;
				}
				try (Statement statement = connection.createStatement()) {
					for (final SqlOperation operation : registry.createSql(table, SqlType.CREATE)) {
						statement.execute(operation.getSqlText());
					}
				}
				if (!connection.getAutoCommit()) {
					connection.commit();
				}
			}
		}
		return client;
	}

	private static boolean exists(final Connection connection, final String table) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.executeQuery("SELECT * FROM " + table + " WHERE 1 = 0").close();
			return true;
		} catch (final SQLException e) {
			if (!connection.getAutoCommit()) {
				connection.rollback();
			}
			return false;
		}
	}
}
