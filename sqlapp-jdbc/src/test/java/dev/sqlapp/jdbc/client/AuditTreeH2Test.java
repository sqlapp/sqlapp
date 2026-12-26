/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

/** Audit values in tree writes and entity sessions, on H2. */
class AuditTreeH2Test {

	@DbTable("folder")
	public static class Folder {
		public Integer id;
		public String name;
		@DbCreatedAt
		public LocalDateTime createdAt;
		@DbUpdatedAt
		public LocalDateTime updatedAt;
		@DbCreatedBy
		public String createdBy;
		@DbUpdatedBy
		public String updatedBy;
		@DbVersion
		public Long version;
		@DbChildren
		public List<Doc> docs = new ArrayList<>();

		public Folder() {
		}

		Folder(final int id, final Doc... docs) {
			this.id = id;
			this.name = "f" + id;
			this.docs.addAll(List.of(docs));
		}
	}

	@DbTable("doc")
	public static class Doc {
		public Integer id;
		public Integer folderId;
		public String title;
		@DbCreatedAt
		public LocalDateTime createdAt;
		@DbUpdatedBy(source = AuditSource.DATABASE)
		public String updatedBy;

		public Doc() {
		}

		Doc(final int id) {
			this.id = id;
			this.title = "d" + id;
		}
	}

	/** Advances one second at every reading. */
	static final class SteppingClock extends Clock {
		Instant next = Instant.parse("2026-12-25T00:00:00Z");
		final AtomicInteger reads = new AtomicInteger();

		@Override
		public ZoneId getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(final ZoneId zone) {
			throw new UnsupportedOperationException();
		}

		@Override
		public Instant instant() {
			reads.incrementAndGet();
			final Instant now = next;
			next = next.plusSeconds(1);
			return now;
		}
	}

	private TestDatabase database;
	private SteppingClock clock;
	private final List<Object> actors = new ArrayList<>();
	private final AtomicInteger actorCalls = new AtomicInteger();
	private SqlappJdbcClient jdbc;

	TestDatabase database() throws Exception {
		return TestDatabase.h2();
	}

	static Catalog catalog() {
		final Table folder = new Table("folder");
		folder.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		folder.getColumns().add(new Column("name").setDataType(DataType.VARCHAR).setLength(20));
		folder.getColumns().add(new Column("created_at").setDataType(DataType.TIMESTAMP).setLength(3));
		folder.getColumns().add(new Column("updated_at").setDataType(DataType.TIMESTAMP).setLength(3));
		folder.getColumns().add(new Column("created_by").setDataType(DataType.VARCHAR).setLength(20));
		folder.getColumns().add(new Column("updated_by").setDataType(DataType.VARCHAR).setLength(20));
		folder.getColumns().add(new Column("version").setDataType(DataType.BIGINT));
		folder.setPrimaryKey("pk_folder", folder.getColumns().get("id"));
		final Table doc = new Table("doc");
		doc.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		doc.getColumns().add(new Column("folder_id").setDataType(DataType.INT).setNotNull(true));
		doc.getColumns().add(new Column("title").setDataType(DataType.VARCHAR).setLength(20));
		doc.getColumns().add(new Column("created_at").setDataType(DataType.TIMESTAMP).setLength(3));
		doc.getColumns()
				.add(new Column("updated_by").setDataType(DataType.VARCHAR).setLength(20).setDefaultValue("'db'"));
		doc.setPrimaryKey("pk_doc", doc.getColumns().get("id"));
		final Catalog catalog = new Catalog();
		final Schema schema = new Schema();
		schema.getTables().add(folder);
		schema.getTables().add(doc);
		catalog.getSchemas().add(schema);
		doc.getConstraints().addForeignKeyConstraint("fk_doc_folder", doc.getColumns().get("folder_id"),
				folder.getColumns().get("id"));
		return catalog;
	}

	@BeforeEach
	void setUp() throws Exception {
		database = database();
		WriteFixture.create(database, SqlappJdbcClient.builder(database).build().dialect(), catalog());
		clock = new SteppingClock();
		jdbc = SqlappJdbcClient.builder(database).schema(catalog()).auditClock(clock).auditActorProvider(() -> {
			final int call = actorCalls.getAndIncrement();
			return call < actors.size() ? actors.get(call) : "user" + call;
		}).register(Folder.class, Doc.class).build();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
	}

	private static LocalDateTime at(final int second) {
		return LocalDateTime.parse("2026-12-25T00:00:00").plusSeconds(second);
	}

	private Folder folder(final int id) {
		return jdbc.find(Folder.class, id).orElseThrow();
	}

	private int rows(final String table) {
		return jdbc.sql("SELECT COUNT(*) FROM \"" + table + "\"").query(Integer.class).single();
	}

	@Test
	void aTreeSharesOneTimeAndActor() {
		final Doc first = new Doc(10);
		final Doc second = new Doc(11);
		second.updatedBy = "stale";
		final Folder root = new Folder(1, first, second);
		final TreeWriteResult result = jdbc.insertTree(root);
		assertEquals(1, clock.reads.get());
		assertEquals(1, actorCalls.get());
		for (final LocalDateTime value : List.of(root.createdAt, root.updatedAt, first.createdAt, second.createdAt)) {
			assertEquals(at(0), value);
		}
		assertEquals("user0", root.createdBy);
		assertEquals(0L, root.version);
		assertEquals(at(0), result.generatedValuesOf(first).get("created_at"));
		assertEquals("stale", second.updatedBy, "a database value is not read back");
		assertEquals("db", jdbc.find(Doc.class, 11).orElseThrow().updatedBy);
		assertEquals(at(0), folder(1).updatedAt);
		assertEquals(at(0), jdbc.find(Doc.class, 10).orElseThrow().createdAt);
	}

	@Test
	void eachRootBatchTakesItsOwnTime() {
		final List<Folder> roots = List.of(new Folder(1, new Doc(10)), new Folder(2), new Folder(3, new Doc(30)));
		jdbc.batchInsertTree(roots, WriteOptions.defaults().batchSize(2));
		assertEquals(2, clock.reads.get());
		assertEquals(2, actorCalls.get());
		assertEquals(at(0), roots.get(0).createdAt);
		assertEquals(at(0), roots.get(0).docs.get(0).createdAt);
		assertEquals(at(0), roots.get(1).createdAt);
		assertEquals(at(1), roots.get(2).createdAt);
		assertEquals(at(1), roots.get(2).docs.get(0).createdAt);
		assertEquals("user1", folder(3).createdBy);
	}

	@Test
	void aSuppliedCreatedValueIsKept() {
		final Doc doc = new Doc(10);
		doc.createdAt = LocalDateTime.parse("2020-01-01T00:00:00.12345");
		final Folder root = new Folder(1, doc);
		root.createdBy = "importer";
		jdbc.insertTree(root);
		assertEquals(LocalDateTime.parse("2020-01-01T00:00:00.123"), doc.createdAt);
		assertEquals(doc.createdAt, jdbc.find(Doc.class, 10).orElseThrow().createdAt);
		assertEquals("importer", folder(1).createdBy);
		assertEquals("user0", folder(1).updatedBy);
	}

	@Test
	void aFailingBatchKeepsTheValuesOfEarlierBatches() {
		actors.add("alice");
		actors.add(null);
		final List<Folder> roots = List.of(new Folder(1), new Folder(2));
		final TreeWriteException e = assertThrows(TreeWriteException.class,
				() -> jdbc.batchInsertTree(roots, WriteOptions.defaults().batchSize(1)));
		assertEquals(WriteException.Reason.INVALID_INPUT, e.getReason(), e.getMessage());
		assertEquals(TransactionOutcome.ROLLED_BACK, e.getResult().getTransactionOutcome());
		assertEquals(at(0), roots.get(0).createdAt, "the executed batch keeps its values");
		assertEquals("alice", roots.get(0).createdBy);
		assertNull(roots.get(1).createdAt);
		assertNull(roots.get(1).createdBy);
		assertEquals(0, rows("folder"));
	}

	@Test
	void sessionUpdatesSetTheUpdatedValuesOnly() {
		jdbc.insertTree(new Folder(1, new Doc(10)));
		final TreeWriteResult result = jdbc.execute(Folder.class, session -> {
			session.select(Folder.class);
			while (session.next(Folder.class)) {
				final Folder folder = session.getEntity(Folder.class);
				folder.name = "renamed";
				folder.createdBy = "mallory";
				folder.createdAt = null;
				session.update(folder);
			}
		});
		assertEquals(1, result.getUpdateCount());
		final Folder stored = folder(1);
		assertEquals("renamed", stored.name);
		assertEquals("user0", stored.createdBy, "created values are kept");
		assertEquals(at(0), stored.createdAt);
		assertEquals(at(1), stored.updatedAt);
		assertEquals("user1", stored.updatedBy);
		assertEquals(1L, stored.version);
	}

	@Test
	void sessionChildrenCreatedBelowSelectedRows() {
		jdbc.insertTree(new Folder(1));
		jdbc.execute(Folder.class, session -> {
			session.select(Folder.class);
			while (session.next(Folder.class)) {
				final Doc doc = session.newEntity(session.getEntity(Folder.class), Doc::new);
				doc.id = 20;
				doc.title = "new";
			}
		});
		final Doc doc = jdbc.find(Doc.class, 20).orElseThrow();
		assertEquals(at(1), doc.createdAt);
		assertEquals("db", doc.updatedBy);
	}
}
