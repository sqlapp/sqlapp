/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/** Import policy against H2 binary storage; not a SQL Server engine test. */
class RowversionImportTest {
	@TempDir
	Path directory;

	@DbTable("versioned")
	public record Mapped(Integer id, String name, byte[] revision) {
	}

	@DbTable("versioned")
	public record Unmapped(Integer id, String name) {
	}

	private SqlappJdbcClient client(final TestDatabase database, final Class<?> type) throws Exception {
		// Fixed default only supplies storage for the read-only Schema column.
		database.execute("CREATE TABLE \"versioned\" (\"revision\" VARBINARY(8) DEFAULT X'010203' NOT NULL,"
				+ " \"id\" INT DEFAULT 7 PRIMARY KEY, \"name\" VARCHAR(30) DEFAULT 'fallback')");
		final Table table = new Table("versioned");
		// First so default-only SQL must deliberately skip this column.
		table.getColumns().add(new Column("revision").setDataType(DataType.ROWVERSION).setNotNull(true));
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true).setDefaultValue("7"));
		table.getColumns().add(new Column("name").setDataType(DataType.VARCHAR).setLength(30).setDefaultValue("'fallback'"));
		table.setPrimaryKey("pk_versioned", table.getColumns().get("id"));
		return SqlappJdbcClient.builder(database).schema(table).register(type).build();
	}

	private static Class<?> type(final boolean mapped) {
		return mapped ? Mapped.class : Unmapped.class;
	}

	private static void assertOmitted(final List<String> statements) {
		assertFalse(statements.isEmpty());
		statements.forEach(sql -> assertFalse(sql.contains("revision"), sql));
	}

	private static ImportResult execute(final FileImport input, final ImportOperation operation) {
		return switch (operation) {
		case INSERT -> input.insert();
		case UPDATE -> input.update();
		case MERGE -> input.merge();
		};
	}

	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void csvAndJsonOmitAbsentRowversionAndRejectPresentRowversion(final boolean mapped) throws Exception {
		final TestDatabase database = TestDatabase.h2();
		try {
			final var jdbc = client(database, type(mapped));
			for (final String extension : List.of("csv", "jsonl")) {
				for (final ImportOperation operation : ImportOperation.values()) {
					database.execute("DELETE FROM \"versioned\"", "INSERT INTO \"versioned\" (\"id\") VALUES (1)");
					final int id = operation == ImportOperation.UPDATE ? 1 : 2;
					final Path path = directory.resolve("rows." + extension);
					Files.writeString(path, extension.equals("csv") ? "id,name\n" + id + ",new\n"
							: "{\"id\":" + id + ",\"name\":\"new\"}\n");
					final var input = jdbc.importFile(path).into(type(mapped));
					final var report = input.validate(operation);
					assertTrue(report.isValid(), report.getErrors().toString());
					database.preparedSql.clear();
					final var result = execute(input, operation);
					assertEquals(1, result.getAffectedRows().orElseThrow());
					assertEquals(List.of("id", "name"), result.getWrittenColumns());
					assertFalse(result.getMissingColumns().contains("revision"));
					assertOmitted(database.preparedSql);
					assertEquals("new", jdbc.sql("SELECT \"name\" FROM \"versioned\" WHERE \"id\" = " + id)
							.query(String.class).single());
					Files.writeString(path, extension.equals("csv") ? "id,name,revision\n3,bad,AQ==\n"
							: "{\"id\":3,\"name\":\"bad\",\"revision\":\"AQ==\"}\n");
					final var invalid = jdbc.importFile(path).into(type(mapped));
					final var errors = invalid.validate(operation).getErrors();
					assertEquals(1, errors.size(), errors.toString());
					assertEquals(ImportError.Code.READ_ONLY_COLUMN, errors.getFirst().code());
					assertEquals("revision", errors.getFirst().column());
					assertTrue(errors.getFirst().detail().contains("read-only"));
					database.preparedSql.clear();
					assertThrows(ImportValidationException.class, () -> execute(invalid, operation));
					assertTrue(database.preparedSql.isEmpty(), database.preparedSql.toString());
				}
			}
		} finally {
			database.shutdown();
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void defaultOnlyJsonInsertDoesNotUseRowversionAsTheDefaultColumn(final boolean mapped) throws Exception {
		final TestDatabase database = TestDatabase.h2();
		try {
			final var jdbc = client(database, type(mapped));
			final Path path = Files.writeString(directory.resolve("defaults.jsonl"), "{}\n");
			final var input = jdbc.importFile(path).into(type(mapped));
			assertTrue(input.validate(ImportOperation.INSERT).isValid());
			database.preparedSql.clear();
			final var result = input.insert();
			assertEquals(1, result.getAffectedRows().orElseThrow());
			assertEquals(List.of("id", "name"), result.getMissingColumns());
			assertOmitted(database.preparedSql);
			assertEquals(7, jdbc.sql("SELECT \"id\" FROM \"versioned\"").query(Integer.class).single());
		} finally {
			database.shutdown();
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void bulkAutomaticColumnsSucceedAndExplicitRowversionIsRefused(final boolean mapped) throws Exception {
		if (mapped)
			bulk(Mapped.class, new Mapped(1, "bulk", new byte[] { 99 }));
		else
			bulk(Unmapped.class, new Unmapped(1, "bulk"));
	}

	private <T> void bulk(final Class<T> type, final T value) throws Exception {
		final TestDatabase database = TestDatabase.h2();
		try {
			final var jdbc = client(database, type);
			database.preparedSql.clear();
			final var result = jdbc.bulkInto(type).from(List.of(value)).insert();
			assertEquals(1, result.getAffectedRows().orElseThrow());
			assertEquals(List.of("id", "name"), result.getWrittenColumns());
			assertFalse(result.getMissingColumns().contains("revision"));
			assertOmitted(database.preparedSql);
			database.preparedSql.clear();
			if (type == Mapped.class) {
				final var error = assertThrows(BulkInputException.class, () -> jdbc.bulkInto(type)
						.from(List.of(value)).columns("id", "name", "revision").insert());
				assertEquals(ImportError.Code.READ_ONLY_COLUMN, error.getErrors().getFirst().code());
			} else {
				assertThrows(IllegalArgumentException.class, () -> jdbc.bulkInto(type)
						.from(List.of(value)).columns("id", "name", "revision").insert());
			}
			assertTrue(database.preparedSql.isEmpty(), database.preparedSql.toString());
		} finally {
			database.shutdown();
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = { true, false })
	void exportedCsvImportsUnchangedWithANonIdentityKey(final boolean mapped) throws Exception {
		final TestDatabase database = TestDatabase.h2();
		try {
			final var jdbc = client(database, type(mapped));
			database.execute("INSERT INTO \"versioned\" (\"id\", \"name\") VALUES (1, 'roundtrip')");
			final Path path = directory.resolve("export.csv");
			assertEquals(List.of("id", "name"), jdbc.exportTable(type(mapped)).to(path).columns());
			assertEquals("\"id\",\"name\"\n\"1\",\"roundtrip\"\n", Files.readString(path));
			database.execute("DELETE FROM \"versioned\"");
			final var input = jdbc.importFile(path).into(type(mapped));
			assertTrue(input.validate(ImportOperation.INSERT).isValid());
			database.preparedSql.clear();
			assertEquals(1, input.insert().getAffectedRows().orElseThrow());
			assertOmitted(database.preparedSql);
			assertEquals("roundtrip", jdbc.sql("SELECT \"name\" FROM \"versioned\"").query(String.class).single());
			assertArrayEquals(new byte[] { 1, 2, 3 }, jdbc.sql("SELECT \"revision\" FROM \"versioned\"")
					.query((rs, row) -> rs.getBytes(1)).single());
		} finally {
			database.shutdown();
		}
	}
}
