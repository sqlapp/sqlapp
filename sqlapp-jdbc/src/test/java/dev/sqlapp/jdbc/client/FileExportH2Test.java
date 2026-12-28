/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.*;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.client.WriteEntities.Employee;

class FileExportH2Test {
	@TempDir
	Path directory;
	TestDatabase database;
	SqlappJdbcClient jdbc;
	Catalog catalog;

	@DbTable("payload")
	public record Payload(Integer id, String text, byte[] bytes, BigDecimal amount, LocalDate day, LocalDateTime stamp,
			OffsetDateTime zoned, OffsetTime clock, LocalTime at) {
	}

	public record Odd(Integer value) {
	}

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		catalog = WriteFixture.catalog();
		final Table table = new Table("payload");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("text").setDataType(DataType.VARCHAR).setLength(100));
		table.getColumns().add(new Column("bytes").setDataType(DataType.VARBINARY).setLength(100));
		table.getColumns().add(new Column("amount").setDataType(DataType.DECIMAL).setLength(20).setScale(4));
		table.getColumns().add(new Column("day").setDataType(DataType.DATE));
		table.getColumns().add(new Column("stamp").setDataType(DataType.TIMESTAMP).setLength(9).setScale(9));
		table.getColumns()
				.add(new Column("zoned").setDataType(DataType.TIMESTAMP_WITH_TIMEZONE).setLength(9).setScale(9));
		table.getColumns().add(new Column("clock").setDataType(DataType.TIME_WITH_TIMEZONE).setLength(9).setScale(9));
		table.getColumns().add(new Column("at").setDataType(DataType.TIME).setScale(0));
		table.setPrimaryKey("pk_payload", table.getColumns().get("id"));
		catalog.getSchemas().get(0).getTables().add(table);
		jdbc = SqlappJdbcClient.builder(database).schema(catalog).register(Employee.class, Payload.class).build();
		WriteFixture.create(database, jdbc.dialect(), catalog);
		database.events.clear();
		database.preparedSql.clear();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.failing.clear();
		database.shutdown();
	}

	@Test
	void csvRoundTripPreservesNullEmptyQuotesSpacesUnicodeAndLineBreaks() throws Exception {
		jdbc.insert(new Employee(null, "A", " 日本,\"x\"\r\n\n ", 3, ""));
		jdbc.insert(new Employee(null, "B", "", null, null));
		final Path path = directory.resolve("employee.csv");
		database.preparedSql.clear();
		final ExportResult result = jdbc.exportTable(Employee.class).to(path);
		assertEquals(2, result.rows());
		assertEquals(List.of("code", "name", "dept_id", "note"), result.columns());
		assertEquals(List.of(List.of("code")), result.candidateMatchKeys());
		assertEquals("CSV_V1", result.formatVersion());
		assertNotNull(result.streamingProfile());
		assertEquals(1, database.preparedSql.size());
		assertFalse(database.preparedSql.get(0).contains("*"));
		assertTrue(Files.readString(path).startsWith("\"code\",\"name\",\"dept_id\",\"note\"\n"));
		assertTrue(result.eligibility().stream().allMatch(e -> e.blockers().isEmpty()));
		jdbc.sql("DELETE FROM \"employee\"").update();
		jdbc.importFile(path).into(Employee.class).insert();
		final var values = jdbc.sql("SELECT * FROM \"employee\" ORDER BY \"code\"").query(Employee.class).list();
		assertEquals(" 日本,\"x\"\r\n\n ", values.get(0).getName());
		assertEquals("", values.get(0).getNote());
		assertEquals("", values.get(1).getName());
		assertNull(values.get(1).getNote());
		assertNull(values.get(1).getDeptId());
	}

	@Test
	void scalarRoundTripUsesPairedCodecs() throws Exception {
		final Payload expected = new Payload(7, "", new byte[] { 0, (byte) 255 },
				new BigDecimal("1234567890123456.7890"), LocalDate.of(2024, 2, 29),
				LocalDateTime.parse("2026-01-02T03:04:05.123456789"),
				OffsetDateTime.parse("2026-01-02T03:04:05.123456789+09:30"),
				OffsetTime.parse("03:04:05.123456789-03:30"), LocalTime.of(12, 34, 56));
		jdbc.insert(expected);
		assertEquals(expected.stamp(), jdbc.sql("SELECT \"stamp\" FROM \"payload\" WHERE \"id\"=7")
				.query((rs, row) -> rs.getObject(1, LocalDateTime.class)).single(), "source JDBC timestamp");
		jdbc.insert(new Payload(8, null, new byte[0], BigDecimal.ZERO, null, null, null, null, null));
		jdbc.insert(new Payload(9, null, null, null, null, null, null, null, null));
		final Path path = directory.resolve("payload.csv");
		jdbc.exportTable(Payload.class).to(path);
		assertTrue(Files.readString(path).contains("\"AP8=\""));
		jdbc.sql("DELETE FROM \"payload\"").update();
		jdbc.importFile(path).into(Payload.class).insert();
		final var actual = jdbc.sql("SELECT * FROM \"payload\" ORDER BY \"id\"").query(Payload.class).list();
		assertArrayEquals(expected.bytes(), actual.get(0).bytes());
		assertEquals(expected.amount(), actual.get(0).amount());
		assertEquals(expected.day(), actual.get(0).day());
		assertEquals(expected.stamp(), actual.get(0).stamp());
		assertEquals(expected.zoned(), actual.get(0).zoned());
		assertEquals(expected.clock(), actual.get(0).clock());
		assertEquals(expected.at(), actual.get(0).at());
		assertArrayEquals(new byte[0], actual.get(1).bytes());
		assertNull(actual.get(2).bytes());
	}

	@Test
	void malformedBinaryIsRejectedBeforeAnyWrite() throws Exception {
		for (final String text : List.of("AP8", "AP8_", "AP8= ", "AB==", " A P 8 =", "AP8==")) {
			final Path path = directory.resolve("bad.csv");
			Files.writeString(path, "id,bytes\n1,AP8=\n2," + text + "\n");
			final var failure = assertThrows(ImportValidationException.class,
					() -> jdbc.importFile(path).into(Payload.class).insert());
			assertTrue(
					failure.getReport().getErrors().stream().anyMatch(e -> e.code() == ImportError.Code.INVALID_VALUE));
			assertEquals(0, jdbc.sql("SELECT * FROM \"payload\"").query(Payload.class).count());
		}
	}

	@Test
	void singleNullColumnIsNotSkippedAndEligibilityReportsMissingRequiredColumns() throws Exception {
		jdbc.insert(new Employee(null, "A", null, null, null));
		final Path path = directory.resolve("null.csv");
		final var result = jdbc.exportTable(Employee.class).columns("name").to(path);
		assertEquals("\"name\"\n\n", Files.readString(path));
		assertFalse(result.eligibility().get(0).blockers().isEmpty());
		try (var reader = new DelimitedReader(path, StandardCharsets.UTF_8, ImportFormat.CSV)) {
			reader.read();
			assertNull(reader.read().values().get(0));
			assertNull(reader.read());
		}
	}

	@Test
	void identityExplicitOrderEmptyTableAndNoOverwrite() throws Exception {
		final Path empty = directory.resolve("empty.csv");
		final var result = jdbc.exportTable(Employee.class).includeIdentity().columns("note", "id", "code").to(empty);
		assertEquals(0, result.rows());
		assertEquals("\"note\",\"id\",\"code\"\n", Files.readString(empty));
		assertThrows(ExportException.class, () -> jdbc.exportTable(Employee.class).to(empty));
		assertEquals("\"note\",\"id\",\"code\"\n", Files.readString(empty));
		assertThrows(IllegalArgumentException.class,
				() -> jdbc.exportTable(Employee.class).columns("id").to(directory.resolve("id.csv")));
		assertThrows(IllegalArgumentException.class,
				() -> jdbc.exportTable(Employee.class).columns("code", "CODE").to(directory.resolve("dup.csv")));
		assertThrows(IllegalArgumentException.class,
				() -> jdbc.exportTable(Employee.class).to(directory.resolve("bad.tsv")));
		assertThrows(IllegalArgumentException.class,
				() -> jdbc.exportTable(Employee.class).to(directory.toAbsolutePath().getRoot()));
	}

	@Test
	void generatedSqlDoesNotInterpretTemplateMarkersInsideQuotedIdentifiers() throws Exception {
		final Table table = new Table("t/*if false*/");
		table.getColumns().add(new Column("v/*end*/").setDataType(DataType.INT));
		catalog.getSchemas().get(0).getTables().add(table);
		for (final var ddl : jdbc.dialect().createSqlFactoryRegistry().createSql(table,
				dev.sqlapp.data.db.sql.SqlType.CREATE)) {
			database.execute(ddl.getSqlText());
		}
		database.execute("INSERT INTO \"t/*if false*/\" (\"v/*end*/\") VALUES (7)");
		final var odd = SqlappJdbcClient.builder(database).schema(catalog)
				.register(EntityMapping.of(Odd.class).table(table.getName()).column("value", "v/*end*/")).build();
		final Path path = directory.resolve("odd.csv");
		assertEquals(1, odd.exportTable(Odd.class).to(path).rows());
		assertEquals("\"v/*end*/\"\n\"7\"\n", Files.readString(path));
	}

	@Test
	void identityRoundTripRequiresBothOptInsAndPreservesId() throws Exception {
		jdbc.insert(new Employee(null, "A", "name", null, null));
		final Long id = jdbc.sql("SELECT * FROM \"employee\"").query(Employee.class).single().getId();
		final Path path = directory.resolve("identities.csv");
		jdbc.exportTable(Employee.class).includeIdentity().to(path);
		jdbc.sql("DELETE FROM \"employee\"").update();
		assertThrows(ImportValidationException.class, () -> jdbc.importFile(path).into(Employee.class).insert());
		jdbc.importFile(path).into(Employee.class).keepIdentity().insert();
		assertEquals(id, jdbc.sql("SELECT * FROM \"employee\"").query(Employee.class).single().getId());
	}

	@Test
	void generatedAndUnsupportedColumnsAreRefusedBeforeCreatingOutput() throws Exception {
		final var generated = SqlappJdbcClient.builder(database).schema(catalog)
				.register(EntityMapping.of(Employee.class).generated("note")).build();
		final Path path = directory.resolve("generated.csv");
		assertThrows(IllegalArgumentException.class,
				() -> generated.exportTable(Employee.class).columns("note").to(path));
		assertFalse(Files.exists(path));
		assertFalse(generated.exportTable(Employee.class).to(path).columns().contains("note"));
		catalog.getSchemas().get(0).getTables().get("payload").getColumns().get("bytes").setDataType(DataType.BLOB);
		final var lob = SqlappJdbcClient.builder(database).schema(catalog).register(Payload.class).build();
		final Path unsupported = directory.resolve("unsupported.csv");
		assertThrows(IllegalArgumentException.class, () -> lob.exportTable(Payload.class).to(unsupported));
		assertFalse(Files.exists(unsupported));
	}

	@Test
	void closeFailureIsNotReportedAsSuccess() throws Exception {
		final Path path = directory.resolve("close.csv");
		final var exporter = new FileExport(jdbc, jdbc.binding(Employee.class), new FileExport.OutputFiles() {
			public OutputStream create(final Path target) throws IOException {
				return new FilterOutputStream(Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
					@Override
					public void close() throws IOException {
						super.close();
						throw new IOException("injected close failure");
					}
				};
			}

			public void delete(final Path target) throws IOException {
				Files.delete(target);
			}
		});
		assertThrows(ExportException.class, () -> exporter.to(path));
		assertFalse(Files.exists(path));
	}

	@Test
	void borrowedTransactionIsUntouched() throws Exception {
		try (var connection = database.getConnection()) {
			connection.setAutoCommit(false);
			final var borrowed = SqlappJdbcClient.builder(connection).schema(catalog).register(Employee.class).build();
			database.events.clear();
			borrowed.exportTable(Employee.class).to(directory.resolve("borrowed.csv"));
			assertTrue(database.events.isEmpty());
			assertFalse(connection.isClosed());
			assertFalse(connection.getAutoCommit());
			connection.rollback();
		}
	}

	@Test
	void queryAndEncodingFailuresDeleteNewOutput() throws Exception {
		jdbc.insert(new Employee(null, "A", "日本", null, null));
		final Path query = directory.resolve("query.csv");
		database.failing.add("prepareStatement");
		assertThrows(ExportException.class, () -> jdbc.exportTable(Employee.class).to(query));
		assertFalse(Files.exists(query));
		database.failing.clear();
		final Path encoding = directory.resolve("encoding.csv");
		assertThrows(ExportException.class,
				() -> jdbc.exportTable(Employee.class).charset(StandardCharsets.US_ASCII).to(encoding));
		assertFalse(Files.exists(encoding));
		assertEquals(database.opened.get(), database.closed.get());
	}

	@Test
	void writerAndCleanupFailuresRetainEvidence() throws Exception {
		final Path path = directory.resolve("partial.csv");
		final var exporter = new FileExport(jdbc, jdbc.binding(Employee.class), new FileExport.OutputFiles() {
			public OutputStream create(final Path target) throws IOException {
				return new FilterOutputStream(Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
					@Override
					public void write(final byte[] bytes, final int offset, final int length) throws IOException {
						throw new IOException("injected writer failure");
					}
				};
			}

			public void delete(final Path target) throws IOException {
				throw new IOException("injected cleanup failure");
			}
		});
		final var failure = assertThrows(ExportException.class, () -> exporter.to(path));
		assertEquals(path, failure.getPartialFile());
		assertTrue(Files.exists(path));
		assertTrue(failure.getCause().getSuppressed().length > 0);
	}
}
