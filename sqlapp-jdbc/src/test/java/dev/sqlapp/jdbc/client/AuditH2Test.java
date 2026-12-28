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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

/** Audit values ({@link DbCreatedAt} and the other roles) on H2. */
class AuditH2Test {

	private static final ZoneOffset ZONE = ZoneOffset.ofHours(9);

	@DbTable("audited_note")
	public static class Note {
		public Integer id;
		public String body;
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

		public Note() {
		}

		Note(final int id, final String body) {
			this.id = id;
			this.body = body;
		}
	}

	@DbTable("audited_note")
	public record NoteRecord(Integer id, String body, @DbCreatedAt LocalDateTime createdAt,
			@DbUpdatedAt LocalDateTime updatedAt, @DbCreatedBy String createdBy, @DbUpdatedBy String updatedBy) {
	}

	/** The same table without audit roles, for historical values. */
	@DbTable("audited_note")
	public static class PlainNote {
		public Integer id;
		public String body;
		public LocalDateTime createdAt;
		public LocalDateTime updatedAt;
		public String createdBy;
		public String updatedBy;
	}

	/** Mapped programmatically, without a version. */
	public static class MappedNote {
		public Integer id;
		public String body;
		public LocalDateTime createdAt;
		public LocalDateTime updatedAt;
		public String createdBy;
		public String updatedBy;
	}

	@DbTable("zoned_note")
	public static class ZonedNote {
		public Integer id;
		@DbCreatedAt
		public OffsetDateTime createdAt;
		@DbUpdatedAt
		public Instant updatedAt;
		@DbCreatedBy
		public Long createdBy;
		@DbUpdatedBy
		public Long updatedBy;
	}

	@DbTable("db_note")
	public static class DbNote {
		public Integer id;
		public String body;
		@DbCreatedAt(source = AuditSource.DATABASE)
		public LocalDateTime createdAt;
		@DbUpdatedBy(source = AuditSource.DATABASE)
		public String updatedBy;
	}

	/** A clock that counts its readings. */
	static final class TestClock extends Clock {
		Instant now;
		final AtomicInteger reads = new AtomicInteger();

		TestClock(final Instant now) {
			this.now = now;
		}

		@Override
		public ZoneId getZone() {
			return ZONE;
		}

		@Override
		public Clock withZone(final ZoneId zone) {
			throw new UnsupportedOperationException();
		}

		@Override
		public Instant instant() {
			reads.incrementAndGet();
			return now;
		}
	}

	private TestDatabase database;
	private TestClock clock;
	private final AtomicInteger actorCalls = new AtomicInteger();
	private Object actor = "alice";
	private SqlappJdbcClient jdbc;

	TestDatabase database() throws Exception {
		return TestDatabase.h2();
	}

	static Catalog catalog() {
		final Table note = new Table("audited_note");
		note.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		note.getColumns().add(new Column("body").setDataType(DataType.VARCHAR).setLength(20));
		note.getColumns().add(new Column("created_at").setDataType(DataType.TIMESTAMP).setLength(3));
		note.getColumns().add(new Column("updated_at").setDataType(DataType.TIMESTAMP).setLength(3));
		note.getColumns().add(new Column("created_by").setDataType(DataType.VARCHAR).setLength(20));
		note.getColumns().add(new Column("updated_by").setDataType(DataType.VARCHAR).setLength(20));
		note.getColumns().add(new Column("version").setDataType(DataType.BIGINT));
		note.setPrimaryKey("pk_audited_note", note.getColumns().get("id"));
		final Table zoned = new Table("zoned_note");
		zoned.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		zoned.getColumns().add(new Column("created_at").setDataType(DataType.TIMESTAMP_WITH_TIMEZONE).setLength(6));
		zoned.getColumns().add(new Column("updated_at").setDataType(DataType.TIMESTAMP_WITH_TIMEZONE).setLength(6));
		zoned.getColumns().add(new Column("created_by").setDataType(DataType.BIGINT));
		zoned.getColumns().add(new Column("updated_by").setDataType(DataType.BIGINT));
		zoned.setPrimaryKey("pk_zoned_note", zoned.getColumns().get("id"));
		final Table db = new Table("db_note");
		db.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		db.getColumns().add(new Column("body").setDataType(DataType.VARCHAR).setLength(20));
		db.getColumns().add(new Column("created_at").setDataType(DataType.TIMESTAMP).setLength(3)
				.setDefaultValue("CURRENT_TIMESTAMP"));
		db.getColumns()
				.add(new Column("updated_by").setDataType(DataType.VARCHAR).setLength(20).setDefaultValue("'db'"));
		db.setPrimaryKey("pk_db_note", db.getColumns().get("id"));
		final Catalog catalog = new Catalog();
		final Schema schema = new Schema();
		schema.getTables().add(note);
		schema.getTables().add(zoned);
		schema.getTables().add(db);
		catalog.getSchemas().add(schema);
		return catalog;
	}

	private SqlappJdbcClient.Builder builder() {
		return SqlappJdbcClient.builder(database).schema(catalog()).auditClock(clock);
	}

	private Supplier<Object> actor() {
		return () -> {
			actorCalls.incrementAndGet();
			return actor;
		};
	}

	private SqlappJdbcClient client() {
		return builder().auditActorProvider(actor())
				.register(Note.class, NoteRecord.class, PlainNote.class, ZonedNote.class, DbNote.class)
				.register(mapped()).build();
	}

	private static EntityMapping<MappedNote> mapped() {
		return EntityMapping.of(MappedNote.class).table("audited_note").createdAt("createdAt").updatedAt("updatedAt")
				.createdBy("createdBy").updatedBy("updatedBy");
	}

	@BeforeEach
	void setUp() throws Exception {
		database = database();
		WriteFixture.create(database, SqlappJdbcClient.builder(database).build().dialect(), catalog());
		clock = new TestClock(Instant.parse("2026-12-25T01:02:03.123456789Z"));
		jdbc = client();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
	}

	private static LocalDateTime local(final String text) {
		return LocalDateTime.parse(text);
	}

	private static Map<String, Object> audit(final LocalDateTime createdAt, final LocalDateTime updatedAt,
			final String createdBy, final String updatedBy) {
		final Map<String, Object> map = new java.util.LinkedHashMap<>();
		if (createdAt != null) {
			map.put("created_at", createdAt);
		}
		map.put("updated_at", updatedAt);
		if (createdBy != null) {
			map.put("created_by", createdBy);
		}
		map.put("updated_by", updatedBy);
		return map;
	}

	private Note stored(final int id) {
		return jdbc.find(Note.class, id).orElseThrow();
	}

	private int rows(final String table) {
		return jdbc.sql("SELECT COUNT(*) FROM \"" + table + "\"").query(Integer.class).single();
	}

	private static WriteException failure(final WriteException.Reason reason,
			final org.junit.jupiter.api.function.Executable executable) {
		final WriteException e = assertThrows(WriteException.class, executable);
		assertEquals(reason, e.getReason(), e.getMessage());
		return e;
	}

	// ---- insert and update -----------------------------------------------------

	@Test
	void insertSetsEveryRoleAndUpdateKeepsTheCreatedValues() {
		final Note note = new Note(1, "a");
		final WriteResult<Note> inserted = jdbc.insert(note);
		final LocalDateTime first = local("2026-12-25T10:02:03.123");
		assertEquals(first, note.createdAt, "the clock zone gives the local time, rounded to the column");
		assertEquals(first, note.updatedAt);
		assertEquals("alice", note.createdBy);
		assertEquals("alice", note.updatedBy);
		final Map<String, Object> expected = new java.util.LinkedHashMap<>(audit(first, first, "alice", "alice"));
		expected.put("version", 0L);
		assertEquals(expected, inserted.generatedValuesOf(note));
		assertEquals(1, clock.reads.get());
		assertEquals(1, actorCalls.get());
		final Note row = stored(1);
		assertEquals(first, row.createdAt);
		assertEquals(first, row.updatedAt);
		assertEquals("alice", row.createdBy);

		clock.now = Instant.parse("2026-12-25T02:00:00Z");
		actor = "bob";
		note.body = "b";
		note.createdAt = local("2000-01-01T00:00:00");
		note.createdBy = "mallory";
		note.updatedAt = null;
		note.updatedBy = null;
		final WriteResult<Note> updated = jdbc.update(note);
		final LocalDateTime second = local("2026-12-25T11:00:00");
		assertEquals(Map.of("updated_at", second, "updated_by", "bob", "version", 1L), updated.generatedValuesOf(note));
		assertEquals(second, note.updatedAt);
		assertEquals("bob", note.updatedBy);
		assertEquals(local("2000-01-01T00:00:00"), note.createdAt, "an update does not touch created values");
		final Note after = stored(1);
		assertEquals(first, after.createdAt, "the stored created values are kept");
		assertEquals("alice", after.createdBy);
		assertEquals(second, after.updatedAt);
		assertEquals("bob", after.updatedBy);
		assertTrue(updated.getDiagnostics().stream().anyMatch(d -> d.contains("not database commit times")),
				updated.getDiagnostics().toString());
	}

	@Test
	void roundingCarriesIntoTheNextSecond() {
		clock.now = Instant.parse("2026-12-31T14:59:59.9996Z");
		final Note note = new Note(1, "a");
		jdbc.insert(note);
		assertEquals(local("2027-01-01T00:00:00"), note.createdAt);
		assertEquals(note.createdAt, stored(1).createdAt);
		clock.now = Instant.parse("2026-12-25T00:00:00.0004999Z");
		final Note other = new Note(2, "b");
		jdbc.insert(other);
		assertEquals(local("2026-12-25T09:00:00"), other.createdAt);
		assertEquals(other.createdAt, stored(2).createdAt);
	}

	@Test
	void suppliedCreatedValuesArePreservedAsTheyAreStored() {
		final Note note = new Note(1, "a");
		note.createdAt = local("2020-05-06T07:08:09.12345");
		note.createdBy = "importer";
		note.updatedBy = "ignored";
		final WriteResult<Note> result = jdbc.insert(note);
		assertEquals(local("2020-05-06T07:08:09.123"), note.createdAt, "written back as bound");
		assertEquals("importer", note.createdBy);
		assertEquals("alice", note.updatedBy, "updated values are always replaced");
		assertEquals(local("2020-05-06T07:08:09.123"), result.generatedValuesOf(note).get("created_at"));
		final Note row = stored(1);
		assertEquals(note.createdAt, row.createdAt);
		assertEquals("importer", row.createdBy);
		assertEquals(1, actorCalls.get(), "the updated actor still needs the provider");
	}

	@Test
	void aSuppliedCreatorNeedsNoProvider() {
		final SqlappJdbcClient client = builder().register(MappedNote.class).register(
				EntityMapping.of(MappedNote.class).table("audited_note").createdAt("createdAt").createdBy("createdBy"))
				.build();
		final MappedNote note = new MappedNote();
		note.id = 1;
		note.createdBy = "importer";
		client.insert(note);
		assertEquals("importer", stored(1).createdBy);
		final MappedNote missing = new MappedNote();
		missing.id = 2;
		failure(WriteException.Reason.INVALID_INPUT, () -> client.insert(missing));
		assertEquals(1, rows("audited_note"));
	}

	@Test
	void aBatchSharesOneTimeAndActor() {
		final List<Note> notes = List.of(new Note(1, "a"), new Note(2, "b"), new Note(3, "c"));
		final WriteResult<Note> result = jdbc.batchInsert(notes);
		assertEquals(1, clock.reads.get());
		assertEquals(1, actorCalls.get());
		for (final Note note : notes) {
			assertEquals(local("2026-12-25T10:02:03.123"), note.updatedAt);
			assertEquals(note.updatedAt, result.generatedValuesOf(note).get("updated_at"));
		}
		clock.now = Instant.parse("2026-12-25T03:00:00Z");
		notes.forEach(n -> n.body = n.body + "!");
		jdbc.batchUpdate(notes);
		assertEquals(2, clock.reads.get());
		assertEquals(2, actorCalls.get());
		assertEquals(local("2026-12-25T12:00:00"), stored(3).updatedAt);
		assertEquals(local("2026-12-25T10:02:03.123"), stored(3).createdAt);
	}

	@Test
	void deleteTakesNoTimeOrActor() {
		final Note note = new Note(1, "a");
		jdbc.insert(note);
		jdbc.delete(note);
		assertEquals(1, clock.reads.get());
		assertEquals(1, actorCalls.get());
		assertEquals(0, rows("audited_note"));
	}

	@Test
	void updateColumnsAlsoSetsTheUpdatedValues() {
		final Note note = new Note(1, "a");
		jdbc.insert(note);
		clock.now = Instant.parse("2026-12-25T04:00:00Z");
		actor = "carol";
		note.body = "b";
		final WriteResult<Note> result = jdbc.updateColumns(note, "body");
		assertEquals(Map.of("updated_at", local("2026-12-25T13:00:00"), "updated_by", "carol", "version", 1L),
				result.generatedValuesOf(note));
		final Note row = stored(1);
		assertEquals("b", row.body);
		assertEquals("carol", row.updatedBy);
		assertEquals("alice", row.createdBy);
		jdbc.updateColumns(note, "updatedAt");
		failure(WriteException.Reason.INVALID_INPUT, () -> jdbc.updateColumns(note, "createdAt"));
		failure(WriteException.Reason.INVALID_INPUT, () -> jdbc.updateColumns(note, "createdBy"));
	}

	@Test
	void recordsReportTheValuesInTheResult() {
		final NoteRecord record = new NoteRecord(1, "a", null, null, null, null);
		final WriteResult<NoteRecord> result = jdbc.insert(record);
		assertEquals(audit(local("2026-12-25T10:02:03.123"), local("2026-12-25T10:02:03.123"), "alice", "alice"),
				result.generatedValuesOf(record));
		assertNull(record.createdAt());
		assertEquals("alice", stored(1).createdBy);
	}

	@Test
	void programmaticRolesMatchTheAnnotations() {
		final MappedNote note = new MappedNote();
		note.id = 1;
		final WriteResult<MappedNote> result = jdbc.insert(note);
		assertEquals(audit(local("2026-12-25T10:02:03.123"), local("2026-12-25T10:02:03.123"), "alice", "alice"),
				result.generatedValuesOf(note));
		assertEquals("alice", note.createdBy);
		clock.now = Instant.parse("2026-12-25T05:00:00Z");
		jdbc.update(note);
		assertEquals(local("2026-12-25T14:00:00"), note.updatedAt);
		assertEquals(local("2026-12-25T10:02:03.123"), stored(1).createdAt);
	}

	@Test
	void historicalValuesUseATypeWithoutRoles() {
		final PlainNote note = new PlainNote();
		note.id = 1;
		note.createdAt = local("2001-02-03T04:05:06");
		note.updatedAt = local("2002-02-03T04:05:06");
		note.createdBy = "old";
		note.updatedBy = "older";
		jdbc.insert(note);
		final Note row = stored(1);
		assertEquals(local("2002-02-03T04:05:06"), row.updatedAt);
		assertEquals("older", row.updatedBy);
		assertEquals(0, clock.reads.get());
		assertEquals(0, actorCalls.get());
	}

	@Test
	void offsetAndInstantValuesUseTheClock() {
		actor = "42";
		final ZonedNote note = new ZonedNote();
		note.id = 1;
		jdbc.insert(note);
		assertEquals(OffsetDateTime.parse("2026-12-25T10:02:03.123457+09:00"), note.createdAt);
		assertEquals(Instant.parse("2026-12-25T01:02:03.123457Z"), note.updatedAt);
		assertEquals(42L, note.createdBy);
		assertEquals(42L, note.updatedBy);
		final ZonedNote row = jdbc.find(ZonedNote.class, 1).orElseThrow();
		assertTrue(note.createdAt.isEqual(row.createdAt), row.createdAt + " stored for " + note.createdAt);
		assertEquals(note.updatedAt, row.updatedAt);
		assertEquals(42L, row.updatedBy);
	}

	// ---- failures before execution ---------------------------------------------

	@Test
	void aMissingActorFailsBeforeAnySql() {
		final SqlappJdbcClient client = builder().register(Note.class).build();
		database.preparedSql.clear();
		final Note note = new Note(1, "a");
		final WriteException e = failure(WriteException.Reason.INVALID_INPUT, () -> client.insert(note));
		assertTrue(e.getMessage().contains("auditActorProvider"), e.getMessage());
		assertEquals(List.of(), database.preparedSql);
		assertEquals(TransactionOutcome.ROLLED_BACK, e.getResult().getTransactionOutcome());
		assertNull(note.createdAt, "the entity is unchanged");
		assertNull(note.version);
		assertEquals(0, rows("audited_note"));
	}

	@Test
	void aNullFailingOrUnconvertibleActorFails() {
		actor = null;
		failure(WriteException.Reason.INVALID_INPUT, () -> jdbc.insert(new Note(1, "a")));
		final SqlappJdbcClient throwing = builder().auditActorProvider(() -> {
			throw new IllegalStateException("no user");
		}).register(Note.class).build();
		final WriteException e = failure(WriteException.Reason.INVALID_INPUT, () -> throwing.insert(new Note(1, "a")));
		assertTrue(e.getMessage().contains("no user"), e.getMessage());
		actor = "not a number";
		final ZonedNote zoned = new ZonedNote();
		zoned.id = 1;
		failure(WriteException.Reason.INVALID_INPUT, () -> jdbc.insert(zoned));
		assertEquals(0, rows("audited_note"));
		assertEquals(0, rows("zoned_note"));
	}

	@Test
	void mergeAndInsertNotExistsRefuseAuditedEntities() {
		final int opened = database.opened.get();
		for (final Object entity : List.of(new Note(1, "a"), new DbNote())) {
			failure(WriteException.Reason.UNSUPPORTED, () -> jdbc.merge(entity));
			failure(WriteException.Reason.UNSUPPORTED, () -> jdbc.batchMerge(List.of(entity)));
			failure(WriteException.Reason.UNSUPPORTED, () -> jdbc.insertNotExists(entity));
			failure(WriteException.Reason.UNSUPPORTED, () -> jdbc.batchInsertNotExists(List.of(entity)));
		}
		assertEquals(opened, database.opened.get());
		assertEquals(0, clock.reads.get());
		assertEquals(0, actorCalls.get());
	}

	@Test
	void optionsCannotBypassApplicationValues() {
		final Note note = new Note(1, "a");
		failure(WriteException.Reason.INVALID_INPUT,
				() -> jdbc.insert(note, WriteOptions.defaults().useDatabaseDefault("createdAt")));
		failure(WriteException.Reason.INVALID_INPUT,
				() -> jdbc.insert(note, WriteOptions.defaults().defaultWhenNull("updatedBy")));
		final DbNote db = new DbNote();
		db.id = 1;
		failure(WriteException.Reason.INVALID_INPUT,
				() -> jdbc.insert(db, WriteOptions.defaults().defaultWhenNull("createdAt")));
		assertEquals(0, clock.reads.get());
		assertEquals(0, actorCalls.get());
		assertEquals(0, rows("audited_note"));
	}

	// ---- failures after execution ----------------------------------------------

	@Test
	void unconfirmedUpdatesPublishNothing() {
		final Note note = new Note(1, "a");
		jdbc.insert(note);
		final LocalDateTime inserted = note.updatedAt;
		assertEquals(1, jdbc.sql("UPDATE \"audited_note\" SET \"version\" = 5").update());
		clock.now = Instant.parse("2026-12-25T06:00:00Z");
		final WriteException e = failure(WriteException.Reason.VERSION_CONFLICT, () -> jdbc.update(note));
		assertEquals(Map.of(), e.getResult().getEntries().get(0).generatedValues());
		assertEquals(inserted, note.updatedAt, "a failed write sets no value");
		assertEquals(0L, note.version);

		final MappedNote missing = new MappedNote();
		missing.id = 9;
		final WriteResult<MappedNote> result = jdbc.update(missing);
		assertEquals(OptionalLong.of(0), result.getEntries().get(0).affectedCount());
		assertEquals(Map.of(), result.generatedValuesOf(missing));
		assertNull(missing.updatedAt, "no row was updated");
	}

	@Test
	void aFailedInsertSetsNoValue() {
		jdbc.insert(new Note(1, "a"));
		final Note duplicate = new Note(1, "b");
		failure(WriteException.Reason.EXECUTION_FAILED, () -> jdbc.insert(duplicate));
		assertNull(duplicate.createdAt);
		assertNull(duplicate.updatedBy);
		assertNull(duplicate.version);
	}

	// ---- database source -------------------------------------------------------

	@Test
	void databaseValuesAreLeftOutAndNotReadBack() {
		final SqlappJdbcClient client = builder().register(DbNote.class).build();
		final DbNote note = new DbNote();
		note.id = 1;
		note.body = "a";
		note.createdAt = local("2000-01-01T00:00:00");
		note.updatedBy = "stale";
		final WriteResult<DbNote> result = client.insert(note);
		assertEquals(Map.of(), result.generatedValuesOf(note));
		assertEquals(local("2000-01-01T00:00:00"), note.createdAt, "the property is unchanged");
		assertEquals("stale", note.updatedBy);
		DbNote row = client.find(DbNote.class, 1).orElseThrow();
		assertEquals("db", row.updatedBy, "the column default applies");
		assertFalse(row.createdAt.equals(local("2000-01-01T00:00:00")));
		assertTrue(result.getDiagnostics().stream().anyMatch(d -> d.contains("left to the database")),
				result.getDiagnostics().toString());
		assertEquals(1, client.sql("UPDATE \"db_note\" SET \"updated_by\" = 'trigger'").update());
		note.body = "b";
		client.update(note);
		row = client.find(DbNote.class, 1).orElseThrow();
		assertEquals("b", row.body);
		assertEquals("trigger", row.updatedBy, "an update leaves the database column alone");
		final DbNote second = new DbNote();
		second.id = 2;
		client.insert(second, WriteOptions.defaults().useDatabaseDefault("createdAt"));
		failure(WriteException.Reason.INVALID_INPUT, () -> client.updateColumns(note, "updatedBy"));
		assertEquals(0, clock.reads.get());
	}

	// ---- other write paths -----------------------------------------------------

	@Test
	void importsAndBulkInputRefuseApplicationValues() {
		final ImportException bulk = assertThrows(ImportException.class,
				() -> jdbc.bulkInto(Note.class).from(Stream.of(new Note(1, "a"))).insert());
		assertEquals(ImportException.Reason.UNSUPPORTED, bulk.getReason(), bulk.getMessage());
		assertEquals(0, rows("audited_note"));
		assertEquals(0, clock.reads.get());
	}

	@Test
	void bulkInputLeavesDatabaseValuesToTheDatabase() {
		final DbNote note = new DbNote();
		note.id = 1;
		note.body = "a";
		note.updatedBy = "stale";
		jdbc.bulkInto(DbNote.class).from(Stream.of(note)).insert();
		assertEquals("db", jdbc.find(DbNote.class, 1).orElseThrow().updatedBy);
		assertThrows(ImportException.class,
				() -> jdbc.bulkInto(DbNote.class).columns("id", "updatedBy").from(Stream.of(note)).insert());
	}

	// ---- mapping validation ----------------------------------------------------

	@DbTable("audited_note")
	public static class Combined {
		public Integer id;
		@DbCreatedAt
		@DbUpdatedAt
		public LocalDateTime createdAt;
	}

	@DbTable("audited_note")
	public static class Twice {
		public Integer id;
		@DbCreatedAt
		public LocalDateTime createdAt;
		@DbCreatedAt
		public LocalDateTime updatedAt;
	}

	@DbTable("zoned_note")
	public static class PrimitiveActor {
		public Integer id;
		@DbCreatedBy
		public long createdBy;
	}

	@DbTable("audited_note")
	public static class WrongType {
		public Integer id;
		@DbCreatedAt
		public java.util.Date createdAt;
	}

	@DbTable("audited_note")
	public static class InstantOnLocalColumn {
		public Integer id;
		@DbCreatedAt
		public Instant createdAt;
	}

	@DbTable("audited_note")
	public static class AuditedVersion {
		public Integer id;
		@DbVersion
		@DbUpdatedBy
		public Long version;
	}

	@DbTable("audited_note")
	public static class AuditedKey {
		@DbCreatedBy
		public Integer id;
	}

	@DbTable("audited_note")
	public static class Excluded {
		public Integer id;
		@DbTransient
		@DbCreatedAt
		public LocalDateTime createdAt;
	}

	@DbTable("db_note")
	public static class GeneratedDatabaseValue {
		public Integer id;
		@DbGenerated
		@DbCreatedAt(source = AuditSource.DATABASE)
		public LocalDateTime createdAt;
	}

	private void invalid(final String expected, final Class<?> type) {
		invalid(expected, EntityMapping.of(type));
	}

	private void invalid(final String expected, final EntityMapping<?> mapping) {
		final MappingException e = assertThrows(MappingException.class, () -> builder().register(mapping).build());
		assertTrue(e.getMessage().contains(expected), e.getMessage());
	}

	@Test
	void invalidRolesFailWhenTheClientIsBuilt() {
		invalid("combines the audit roles", Combined.class);
		invalid("more than one @DbCreatedAt", Twice.class);
		invalid("primitive", PrimitiveActor.class);
		invalid("must be an Instant", WrongType.class);
		invalid("TIMESTAMP_WITH_TIMEZONE", InstantOnLocalColumn.class);
		invalid("key, version, generated or computed", AuditedVersion.class);
		invalid("key, version, generated or computed", AuditedKey.class);
		invalid("must map a column", Excluded.class);
		invalid("key, version, generated or computed", GeneratedDatabaseValue.class);
		invalid("Unknown property", EntityMapping.of(MappedNote.class).table("audited_note").createdAt("missing"));
		invalid("combines the audit roles", EntityMapping.of(Note.class).createdAt("updatedAt"));
	}

	@Test
	void aProgrammaticRoleReplacesTheAnnotation() {
		// The programmatic role keeps the property but takes the database source.
		final SqlappJdbcClient client = builder().auditActorProvider(actor())
				.register(EntityMapping.of(Note.class).createdAt("createdAt", AuditSource.DATABASE)).build();
		final Note note = new Note(1, "a");
		note.createdAt = local("2001-01-01T00:00:00");
		final WriteResult<Note> result = client.insert(note);
		assertFalse(result.generatedValuesOf(note).containsKey("created_at"));
		assertNull(stored(1).createdAt, "the database source leaves the column out");
	}

	// ---- rounding --------------------------------------------------------------

	@Test
	void roundingHalfUp() {
		assertEquals(Instant.parse("2026-01-01T00:00:00.124Z"),
				AuditValues.round(Instant.parse("2026-01-01T00:00:00.1235Z"), 3));
		assertEquals(Instant.parse("2026-01-01T00:00:00.123Z"),
				AuditValues.round(Instant.parse("2026-01-01T00:00:00.1234999Z"), 3));
		assertEquals(Instant.parse("2026-01-01T00:00:01Z"),
				AuditValues.round(Instant.parse("2026-01-01T00:00:00.5Z"), 0));
		assertEquals(LocalDateTime.parse("2026-01-01T00:00:00.123456789"),
				AuditValues.round(LocalDateTime.parse("2026-01-01T00:00:00.123456789"), 9));
	}
}
