/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.jdbcclient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.DbDataType;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.client.DbChildren;
import dev.sqlapp.jdbc.client.DbColumn;
import dev.sqlapp.jdbc.client.DbCreatedAt;
import dev.sqlapp.jdbc.client.DbCreatedBy;
import dev.sqlapp.jdbc.client.DbForeignKey;
import dev.sqlapp.jdbc.client.DbId;
import dev.sqlapp.jdbc.client.DbTable;
import dev.sqlapp.jdbc.client.DbUpdatedAt;
import dev.sqlapp.jdbc.client.DbUpdatedBy;
import dev.sqlapp.jdbc.client.SchemaDeclaration;
import dev.sqlapp.jdbc.client.SqlappJdbcClient;

/**
 * Audit values set by the application are the values the database stores: the
 * client rounds times to the fractional seconds of the column before it binds
 * them. Every test uses its own range of ids in tables created on first use.
 */
interface AuditValueTests {

	@DbTable("JC_AUD_FOLDER")
	public static class Folder {
		@DbId
		public int id;
		@DbColumn(length = 30)
		public String name;
		@DbCreatedAt
		@DbColumn(scale = 3)
		public LocalDateTime createdAt;
		@DbUpdatedAt
		@DbColumn(scale = 6)
		public LocalDateTime updatedAt;
		@DbCreatedBy
		@DbColumn(length = 20)
		public String createdBy;
		@DbUpdatedBy
		@DbColumn(length = 20)
		public String updatedBy;
		@DbChildren
		public List<Doc> docs = new ArrayList<>();

		public Folder() {
		}

		Folder(final int id, final String name) {
			this.id = id;
			this.name = name;
		}
	}

	@DbTable("JC_AUD_DOC")
	@DbForeignKey(name = "FK_JC_AUD_DOC", properties = "folderId", references = Folder.class)
	public static class Doc {
		@DbId
		public int id;
		public Integer folderId;
		@DbColumn(length = 30)
		public String title;
		@DbCreatedAt
		@DbColumn(scale = 6)
		public LocalDateTime createdAt;
		@DbUpdatedBy
		@DbColumn(length = 20)
		public String updatedBy;

		public Doc() {
		}

		Doc(final int id, final String title) {
			this.id = id;
			this.title = title;
		}
	}

	@DbTable("JC_AUD_ZONED")
	public static class Zoned {
		@DbId
		public int id;
		@DbUpdatedAt
		@DbColumn(type = DataType.TIMESTAMP_WITH_TIMEZONE, scale = 6)
		public OffsetDateTime updatedAt;

		public Zoned() {
		}

		Zoned(final int id) {
			this.id = id;
		}
	}

	/** A clock whose instant the test sets. */
	final class TestClock extends Clock {
		final AtomicReference<Instant> now = new AtomicReference<>();
		private final ZoneId zone;

		TestClock(final ZoneId zone, final String instant) {
			this.zone = zone;
			now.set(Instant.parse(instant));
		}

		@Override
		public ZoneId getZone() {
			return zone;
		}

		@Override
		public Clock withZone(final ZoneId zone) {
			throw new UnsupportedOperationException();
		}

		@Override
		public Instant instant() {
			return now.get();
		}
	}

	DataSource dataSource();

	/**
	 * True when TIMESTAMP has one fixed precision that DDL cannot state, as on SAP
	 * HANA: the declared fractional seconds are then left to the dialect.
	 */
	default boolean fixedTimestampPrecision() {
		return false;
	}

	private SqlappJdbcClient audited(final DataSource dataSource, final Clock clock,
			final AtomicReference<String> actor, final Class<?>... types) throws SQLException {
		final Catalog catalog;
		try (Connection connection = dataSource.getConnection()) {
			final DatabaseMetaData metadata = connection.getMetaData();
			catalog = (Catalog) SchemaDeclaration.builder().declare(types)
					.database(metadata.getDatabaseProductName(), metadata.getDatabaseMajorVersion(),
							metadata.getDatabaseMinorVersion())
					.nameCase(SchemaDeclaration.NameCase.UPPER).build().compile().candidate();
		}
		if (fixedTimestampPrecision()) {
			catalog.getSchemas().get(0).getTables().forEach(table -> table.getColumns().stream()
					.filter(column -> column.getDataType() == DataType.TIMESTAMP)
					.forEach(column -> column.setLength((Long) null)));
		}
		final SqlappJdbcClient client = SqlappJdbcClient.builder(dataSource).schema(catalog).auditClock(clock)
				.auditActorProvider(actor::get).register(types).build();
		final var registry = client.dialect().createSqlFactoryRegistry();
		try (Connection connection = dataSource.getConnection()) {
			// Not DatabaseMetaData.getTables: CockroachDB rejects the PostgreSQL driver's query.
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

	/** Quotes every name that ends with an at sign. */
	private static String sql(final SqlappJdbcClient client, final String text) {
		return TransactionAndVersionTests.NAME.matcher(text)
				.replaceAll(m -> Matcher.quoteReplacement(client.dialect().quote(m.group(1))));
	}

	private static void clear(final SqlappJdbcClient client, final String table, final int from, final int to) {
		client.useTransaction(tx -> tx.sql(sql(tx, "DELETE FROM " + table + "@ WHERE ID@ BETWEEN /*a*/0 AND /*b*/0"))
				.param("a", from).param("b", to).update());
	}

	@Test
	default void auditValuesAreTheStoredValues() throws SQLException {
		// Nanoseconds that every supported precision must round, carrying at .9999995.
		final TestClock clock = new TestClock(ZoneOffset.UTC, "2026-12-25T01:02:03.999999789Z");
		final AtomicReference<String> actor = new AtomicReference<>("alice");
		final SqlappJdbcClient client = audited(dataSource(), clock, actor, Folder.class, Doc.class);
		clear(client, "JC_AUD_DOC", 3000, 3999);
		clear(client, "JC_AUD_FOLDER", 300, 399);

		final Folder folder = new Folder(300, "one");
		client.insert(folder);
		assertNotNull(folder.createdAt);
		assertEquals("alice", folder.createdBy);
		final Folder stored = client.find(Folder.class, 300).orElseThrow();
		assertEquals(folder.createdAt, stored.createdAt, "created time as stored");
		assertEquals(folder.updatedAt, stored.updatedAt, "updated time as stored");
		assertEquals("alice", stored.createdBy);
		assertEquals("alice", stored.updatedBy);
		System.out.println("AUDIT_ROUNDED created=" + folder.createdAt + " updated=" + folder.updatedAt);

		clock.now.set(Instant.parse("2026-12-25T05:06:07.000000501Z"));
		actor.set("bob");
		stored.name = "two";
		client.update(stored);
		final Folder updated = client.find(Folder.class, 300).orElseThrow();
		assertEquals(folder.createdAt, updated.createdAt, "an update keeps the created time");
		assertEquals("alice", updated.createdBy);
		assertEquals(stored.updatedAt, updated.updatedAt);
		assertEquals(LocalDateTime.parse("2026-12-25T05:06:07"), updated.updatedAt.withNano(0));
		assertEquals("bob", updated.updatedBy);
	}

	@Test
	default void treesShareOneTimeAndActorPerRootBatch() throws SQLException {
		final TestClock clock = new TestClock(ZoneOffset.UTC, "2026-12-25T10:20:30.123456789Z");
		final AtomicReference<String> actor = new AtomicReference<>("carol");
		final SqlappJdbcClient client = audited(dataSource(), clock, actor, Folder.class, Doc.class);
		clear(client, "JC_AUD_DOC", 3000, 3999);
		clear(client, "JC_AUD_FOLDER", 300, 399);

		final Folder tree = new Folder(310, "tree");
		tree.docs.add(new Doc(3100, "a"));
		tree.docs.add(new Doc(3101, "b"));
		client.insertTree(tree);
		final Folder root = client.find(Folder.class, 310).orElseThrow();
		assertEquals(tree.createdAt, root.createdAt);
		assertEquals("carol", root.updatedBy);
		for (final Doc doc : tree.docs) {
			assertEquals(310, doc.folderId);
			final Doc read = client.find(Doc.class, doc.id).orElseThrow();
			assertEquals(doc.createdAt, read.createdAt, "child time as stored");
			assertEquals("carol", read.updatedBy);
			assertEquals(tree.createdAt.withNano(0), read.createdAt.withNano(0), "one time for the tree");
		}
	}

	@Test
	default void zonedAuditTimesKeepTheirInstant() throws SQLException {
		final TestClock clock = new TestClock(ZoneOffset.ofHours(9), "2026-12-25T01:02:03.123456789Z");
		final AtomicReference<String> actor = new AtomicReference<>("dave");
		final SqlappJdbcClient probe = SqlappJdbcClient.builder(dataSource()).build();
		final DbDataType<?> type = probe.dialect().getDbDataTypes().getDbTypeStrict(DataType.TIMESTAMP_WITH_TIMEZONE);
		assumeTrue(type != null,
				"no TIMESTAMP WITH TIME ZONE type in " + probe.dialect());
		final SqlappJdbcClient client = audited(dataSource(), clock, actor, Zoned.class);
		clear(client, "JC_AUD_ZONED", 320, 329);

		final Zoned zoned = new Zoned(320);
		client.insert(zoned);
		assertEquals(ZoneOffset.ofHours(9), zoned.updatedAt.getOffset());
		final Zoned stored = client.find(Zoned.class, 320).orElseThrow();
		assertEquals(zoned.updatedAt.toInstant(), stored.updatedAt.toInstant(), "the instant as stored");
		System.out.println("AUDIT_ZONED written=" + zoned.updatedAt + " read=" + stored.updatedAt
				+ (zoned.updatedAt.equals(stored.updatedAt) ? " SAME_OFFSET" : " OFFSET_NORMALIZED"));
	}
}
