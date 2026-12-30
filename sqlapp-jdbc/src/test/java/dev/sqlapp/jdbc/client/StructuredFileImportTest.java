/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.rowiterator.ParquetTableIO;
import dev.sqlapp.jdbc.client.WriteEntities.Employee;

class StructuredFileImportTest {

	@TempDir
	Path directory;

	public record StructuredPayload(Integer id, BigDecimal amount, byte[] payload, java.time.LocalDate day,
			java.time.LocalDateTime stamp) {
	}

	private Path file(final String name, final String text) throws Exception {
		return Files.writeString(directory.resolve(name), text, StandardCharsets.UTF_8);
	}

	private ObjectFileReader reader(final Path path) throws Exception {
		final FileImport settings = new FileImport(null, path);
		return new ObjectFileReader(path, settings, settings.format(settings.resolveFiles()));
	}

	@Test
	void jsonlHeaderOrderNullEmptyZerosAndExactNumbers() throws Exception {
		final var path = file("rows.jsonl",
				"\uFEFF{\"code\":\"001\",\"name\":null,\"n\":12345678901234567890.123456789}\r\n"
						+ "{\"n\":1e20,\"name\":\"\",\"code\":\"002\"}\n");
		String fingerprint;
		try (var reader = reader(path)) {

			assertEquals(Arrays.asList("001", null, "12345678901234567890.123456789"), reader.read().values());
			assertEquals(List.of("1e20", "", "002"), reader.read().values());
			assertNull(reader.read());
			fingerprint = reader.fingerprint();
		}
		try (var reader = reader(path)) {
			while (reader.read() != null) {
			}
			assertEquals(fingerprint, reader.fingerprint());
		}
		Files.writeString(path, "{\"code\":\"changed\"}\n");
		try (var reader = reader(path)) {
			while (reader.read() != null) {
			}
			assertNotEquals(fingerprint, reader.fingerprint());
		}
	}

	@Test
	void yamlSequencePreservesLexemesAndMultilineText() throws Exception {
		try (var reader = reader(
				file("rows.yml", "# title\n- code: 00123\n  name: \"\"\n  note: null\n  number: 123.450\n"
						+ "- note: ~\n  code: '00002'\n  number: 0.1\n  name: |-\n    first\n    second\n"))) {

			assertEquals(Arrays.asList("00123", "", null, "123.450"), reader.read().values());
			final var second = reader.read();
			assertEquals(6, second.number());
			assertEquals(Arrays.asList(null, "00002", "0.1", "first\nsecond"), second.values());
			assertNull(reader.read());
		}
	}

	@Test
	void rejectsDamagedOrAmbiguousObjectRecords() throws Exception {
		for (final String content : List.of("\n", "[]\n", "null\n", "{\"a\":1,\"a\":2}\n", "{\"a\":{\"b\":1}}\n",
				"{\"a\":[1]}\n", "{\"a\":1} {\"a\":2}\n", "{\"a\":NaN}\n")) {
			try (var reader = reader(file("bad.jsonl", content))) {
				assertThrows(ImportReader.MalformedException.class, () -> {
					while (reader.read() != null) {
					}
				}, content);
			}
		}
		for (final String content : List.of("a: 1\n", "- a: 1\n  a: 2\n", "- a: [1]\n", "- a: &id x\n- a: *id\n",
				"- a: !custom x\n", "- a: 1\n---\n- a: 2\n", "- a: {b: 1}\n", "- <<: ignored\n")) {
			try (var reader = reader(file("bad.yaml", content))) {
				assertThrows(ImportReader.MalformedException.class, () -> {
					while (reader.read() != null) {
					}
				}, content);
			}
		}
	}

	@Test
	void acceptsChangingFieldsAndReportsOriginalLine() throws Exception {
		try (var reader = reader(file("varying.jsonl", "{\"code\":\"A\",\"name\":null}\n{\"code\":\"B\"}\n"))) {
			assertEquals(List.of("code", "name"), reader.read().names());
			final var second = reader.read();
			assertEquals(2, second.number());
			assertEquals(List.of("code"), second.names());
			assertNull(reader.read());
		}
		try (var reader = reader(file("varying.yaml", "- code: A\n  name: null\n- code: B\n"))) {
			reader.read();
			final var second = reader.read();
			assertEquals(3, second.number());
			assertEquals(List.of("code"), second.names());
		}
	}

	@Test
	void malformedBytesAndLargeJsonlAreBoundedAndStreaming() throws Exception {
		final var path = directory.resolve("large.jsonl");
		try (var output = Files.newBufferedWriter(path)) {
			for (int i = 0; i < 50_000; i++)
				output.write("{\"code\":\"" + i + "\"}\n");
		}
		try (var reader = reader(path)) {
			for (int i = 0; i < 50_000; i++)
				assertEquals(List.of(Integer.toString(i)), reader.read().values());
			assertNull(reader.read());
		}
		Files.write(path, new byte[] { '{', '"', 'a', '"', ':', '"', (byte) 0xff, '"', '}' });
		try (var reader = reader(path)) {
			assertThrows(java.io.IOException.class, reader::read);
		}
	}

	@Test
	void largeYamlAndOversizedJsonl() throws Exception {
		final var path = directory.resolve("large.yaml");
		try (var output = Files.newBufferedWriter(path)) {
			for (int i = 0; i < 50_000; i++)
				output.write("- code: '" + i + "'\n  note: '" + "x".repeat(80) + "'\n");
		}
		try (var reader = reader(path)) {
			int count = 0;
			while (reader.read() != null)
				count++;
			assertEquals(50_000, count);
		}
		final var longLine = file("too-large.jsonl",
				"{\"code\":\"A\"}\n{\"code\":\"" + "x".repeat(DelimitedReader.MAX_FIELD_LENGTH) + "\"}\n");
		try (var reader = reader(longLine)) {
			reader.read();
			assertEquals(2, assertThrows(ImportReader.MalformedException.class, reader::read).line());
		}
	}

	private Path employeesParquet(final String name, final boolean invalid) throws Exception {
		final Table table = new Table("source");
		table.getColumns().add(new Column("code").setDataType(DataType.VARCHAR));
		table.getColumns().add(new Column("name").setDataType(DataType.VARCHAR));
		table.getRows().add(row -> {
			row.put("code", "001");
			row.put("name", "");
		});
		table.getRows().add(row -> {
			row.put("code", invalid ? "too-long-code" : "002");
			row.put("name", null);
		});
		final Path path = directory.resolve(name);
		ParquetTableIO.write(path, table);
		return path;
	}

	@ParameterizedTest
	@ValueSource(booleans = { false, true })
	void facadeInsertMergeUpdateAndValidationBeforeWrite(final boolean hsql) throws Exception {
		final var database = hsql ? TestDatabase.hsql() : TestDatabase.h2();
		try {
			final var catalog = WriteFixture.catalog();
			WriteFixture.create(database, SqlappJdbcClient.builder(database).build().dialect(), catalog);
			final var jdbc = SqlappJdbcClient.builder(database).schema(catalog).register(Employee.class).build();
			for (final String extension : List.of("jsonl", "yml", "parquet")) {
				database.execute("DELETE FROM \"employee\"");
				final Path path = switch (extension) {
				case "jsonl" ->
					file("rows.jsonl", "{\"code\":\"001\",\"name\":\"\"}\n{\"name\":null,\"code\":\"002\"}\n");
				case "yml" -> file("rows.yml", "- code: '001'\n  name: \"\"\n- code: '002'\n  name: null\n");
				default -> employeesParquet("rows.parquet", false);
				};
				assertTrue(jdbc.importFile(path).into(Employee.class).validate(ImportOperation.INSERT).isValid());
				assertEquals(2, jdbc.importFile(path).into(Employee.class).insert().getReadRows());
				assertEquals(2, jdbc.importFile(path).into(Employee.class).matchKey("code").merge().getReadRows());
				assertEquals(2, jdbc.importFile(path).into(Employee.class).matchKey("code").update().getReadRows());
				final var employees = jdbc.sql("SELECT * FROM \"employee\" ORDER BY \"code\"").query(Employee.class)
						.list();
				assertEquals(2, employees.size());
				assertEquals("", employees.getFirst().getName());
				assertNull(employees.getLast().getName());
				assertEquals("n/a", employees.getFirst().getNote()); // Globally omitted fields retain defaults.
				database.execute("DELETE FROM \"employee\"");
				final Path bad = switch (extension) {
				case "jsonl" -> file("bad.jsonl", "{\"code\":\"A\"}\n{\"code\":\"too-long-code\"}\n");
				case "yml" -> file("bad.yml", "- code: A\n- code: too-long-code\n");
				default -> employeesParquet("bad.parquet", true);
				};
				assertThrows(ImportValidationException.class, () -> jdbc.importFile(bad).into(Employee.class).insert());
				assertTrue(jdbc.sql("SELECT * FROM \"employee\"").query(Employee.class).list().isEmpty());
			}
		} finally {
			database.shutdown();
		}
	}

	@Test
	void parquetPreservesTypedValuesAndEmptySchemaHeader() throws Exception {
		final var table = new Table("typed");
		table.getColumns().add(new Column("amount").setDataType(DataType.DECIMAL).setLength(30).setScale(10));
		table.getColumns().add(new Column("payload").setDataType(DataType.VARBINARY));
		table.getColumns().add(new Column("date").setDataType(DataType.DATE));
		table.getColumns().add(new Column("time").setDataType(DataType.TIMESTAMP));
		final var amount = new BigDecimal("12345678901234567890.1234567890");
		final var timestamp = java.sql.Timestamp.valueOf("2026-12-20 12:34:56.123456789");
		table.getRows().add(row -> {
			row.put("amount", amount);
			row.put("payload", new byte[] { 0, 1, (byte) 255 });
			row.put("date", java.sql.Date.valueOf("2026-12-20"));
			row.put("time", timestamp);
		});
		final var path = directory.resolve("typed.parquet");
		ParquetTableIO.write(path, table);
		String fingerprint;
		try (var reader = new ParquetImportReader(path)) {
			assertEquals(List.of("amount", "payload", "date", "time"), reader.read().values());
			final var values = reader.read().values();
			assertEquals(amount, values.get(0));
			assertArrayEquals(new byte[] { 0, 1, (byte) 255 }, (byte[]) values.get(1));
			assertEquals(java.time.LocalDate.of(2026, 12, 20), values.get(2));
			assertEquals(timestamp.toLocalDateTime(), values.get(3));
			assertNull(reader.read());
			assertEquals(64, reader.fingerprint().length());
			fingerprint = reader.fingerprint();
		}
		try (var reader = new ParquetImportReader(path)) {
			while (reader.read() != null) {
			}
			assertEquals(fingerprint, reader.fingerprint());
		}
		table.getRows().getFirst().put("payload", new byte[] { 0, 1, 0 });
		ParquetTableIO.write(path, table);
		try (var reader = new ParquetImportReader(path)) {
			while (reader.read() != null) {
			}
			assertNotEquals(fingerprint, reader.fingerprint());
		}
		table.getRows().clear();
		ParquetTableIO.write(path, table);
		try (var reader = new ParquetImportReader(path)) {
			assertNotNull(reader.read());
			assertNull(reader.read());
		}
		final var corrupt = file("corrupt.parquet", "not a parquet file");
		try (var reader = new ParquetImportReader(corrupt)) {
			assertThrows(ImportReader.MalformedException.class, reader::read);
		}
		Files.delete(corrupt); // Reader failures also release the local file.
	}

	@Test
	void parquetTypedDatabaseRoundTripAndPrecisionValidation() throws Exception {
		final var table = new Table("structured_payload");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("amount").setDataType(DataType.DECIMAL).setLength(30).setScale(10));
		table.getColumns().add(new Column("payload").setDataType(DataType.VARBINARY).setLength(16));
		table.getColumns().add(new Column("day").setDataType(DataType.DATE));
		table.getColumns().add(new Column("stamp").setDataType(DataType.TIMESTAMP).setScale(9).setLength(9));
		table.setPrimaryKey("pk_structured", table.getColumns().get("id"));
		final var amount = new BigDecimal("12345678901234567890.1234567890");
		final var stamp = java.time.LocalDateTime.parse("2026-12-20T12:34:56.123456789");
		table.getRows().add(row -> {
			row.put("id", 1);
			row.put("amount", amount);
			row.put("payload", new byte[] { 0, 1, (byte) 255 });
			row.put("day", java.sql.Date.valueOf("2026-12-20"));
			row.put("stamp", java.sql.Timestamp.valueOf(stamp));
		});
		final var path = directory.resolve("typed-db.parquet");
		ParquetTableIO.write(path, table);
		final var database = TestDatabase.h2();
		try {
			final var catalog = WriteFixture.catalog();
			final var target = table.clone();
			target.getRows().clear();
			catalog.getSchemas().getFirst().getTables().add(target);
			final var jdbc = SqlappJdbcClient.builder(database).schema(catalog).register(StructuredPayload.class)
					.build();
			WriteFixture.create(database, jdbc.dialect(), catalog);
			final var json = file("typed-db.jsonl", "{\"id\":1,\"amount\":" + amount
					+ ",\"payload\":\"AAH/\",\"day\":\"2026-12-20\",\"stamp\":\"" + stamp + "\"}\n");
			final var yaml = file("typed-db.yaml",
					"- id: 1\n  amount: " + amount + "\n  payload: AAH/\n  day: 2026-12-20\n  stamp: " + stamp + "\n");
			for (final var input : List.of(path, json, yaml)) {
				database.execute("DELETE FROM \"structured_payload\"");
				jdbc.importFile(input).into(StructuredPayload.class).insert();
				final var actual = jdbc.sql("SELECT * FROM \"structured_payload\"").query(StructuredPayload.class)
						.single();
				assertEquals(amount, actual.amount());
				assertArrayEquals(new byte[] { 0, 1, (byte) 255 }, actual.payload());
				assertEquals(java.time.LocalDate.of(2026, 12, 20), actual.day());
				assertEquals(stamp, actual.stamp());
			}
			assertThrows(IllegalArgumentException.class,
					() -> jdbc.importFile(path).into(StructuredPayload.class).charset("UTF-8").insert());
			assertThrows(IllegalArgumentException.class,
					() -> jdbc.importFile(path).into(StructuredPayload.class).sheet(0).insert());
			database.execute("DELETE FROM \"structured_payload\"");
			// A stricter target Schema must reject the file before executing any INSERT.
			target.getColumns().get("stamp").setScale(3);
			final var strict = SqlappJdbcClient.builder(database).schema(catalog).register(StructuredPayload.class)
					.build();
			final var report = strict.importFile(path).into(StructuredPayload.class).validate(ImportOperation.INSERT);
			assertFalse(report.isValid());
			assertEquals(ImportError.Code.OUT_OF_RANGE, report.getErrors().getFirst().code());
			assertThrows(ImportValidationException.class,
					() -> strict.importFile(path).into(StructuredPayload.class).insert());
			assertEquals(0, jdbc.sql("SELECT * FROM \"structured_payload\"").query(StructuredPayload.class).count());
		} finally {
			database.shutdown();
		}
	}
}
