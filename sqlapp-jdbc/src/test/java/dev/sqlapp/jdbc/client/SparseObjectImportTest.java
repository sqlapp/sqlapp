/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.client.WriteEntities.Employee;

class SparseObjectImportTest {
	@TempDir
	Path directory;

	private Path file(final String extension, final String jsonl, final String yaml) throws Exception {
		return Files.writeString(directory.resolve("rows." + extension), extension.equals("jsonl") ? jsonl : yaml);
	}

	private SqlappJdbcClient client(final TestDatabase database) throws Exception {
		final var catalog = WriteFixture.catalog();
		final var jdbc = SqlappJdbcClient.builder(database).schema(catalog).register(Employee.class).build();
		WriteFixture.create(database, jdbc.dialect(), catalog);
		return jdbc;
	}

	private Employee employee(final SqlappJdbcClient jdbc, final String code) {
		return jdbc.sql("SELECT * FROM \"employee\" WHERE \"code\" = /*code*/''").param("code", code)
				.query(Employee.class).single();
	}

	@ParameterizedTest
	@CsvSource({ "jsonl,false", "yaml,false", "jsonl,true", "yaml,true" })
	void sparseInsertUpdateAndMergeKeepOmissionDistinctFromNull(final String extension, final boolean hsql)
			throws Exception {
		final var database = hsql ? TestDatabase.hsql() : TestDatabase.h2();
		try {
			final var jdbc = client(database);
			final var insert = file(extension,
					"{\"code\":\"A\",\"name\":\"Alice\"}\n{\"code\":\"B\",\"note\":null}\n{\"code\":\"C\",\"name\":null,\"note\":\"\"}\n",
					"- code: A\n  name: Alice\n- code: B\n  note: null\n- code: C\n  name: null\n  note: \"\"\n");
			final var inserted = jdbc.importFile(insert).into(Employee.class).insert();
			assertEquals(3, inserted.getReadRows());
			assertEquals(ImportRoute.JDBC_BATCH, inserted.getRoute());
			assertEquals("n/a", employee(jdbc, "A").getNote());
			assertNull(employee(jdbc, "B").getNote());
			assertEquals("", employee(jdbc, "C").getNote());
			assertEquals(List.of("code", "name", "note"), inserted.getWrittenColumns());
			final var update = file(extension,
					"{\"code\":\"A\",\"name\":null}\n{\"code\":\"B\",\"name\":\"Bob\"}\n{\"code\":\"C\"}\n",
					"- code: A\n  name: null\n- code: B\n  name: Bob\n- code: C\n");
			final var updated = jdbc.importFile(update).into(Employee.class).matchKey("code").update();
			assertEquals(3, updated.getReadRows());
			assertEquals(2, updated.getAffectedRows().orElseThrow());
			assertNull(employee(jdbc, "A").getName());
			assertEquals("n/a", employee(jdbc, "A").getNote());
			assertEquals("Bob", employee(jdbc, "B").getName());
			assertNull(employee(jdbc, "B").getNote());
			final var merge = file(extension,
					"{\"code\":\"B\",\"note\":\"changed\"}\n{\"code\":\"D\"}\n{\"code\":\"E\",\"name\":\"Eve\",\"note\":null}\n",
					"- code: B\n  note: changed\n- code: D\n- code: E\n  name: Eve\n  note: null\n");
			jdbc.importFile(merge).into(Employee.class).matchKey("code").merge();
			assertEquals("Bob", employee(jdbc, "B").getName());
			assertEquals("changed", employee(jdbc, "B").getNote());
			assertEquals("n/a", employee(jdbc, "D").getNote());
			assertNull(employee(jdbc, "E").getNote());
		} finally {
			database.shutdown();
		}
	}

	@ParameterizedTest
	@CsvSource({ "jsonl,false", "yaml,false", "jsonl,true", "yaml,true" })
	void schemaAliasesOptionalMappingsAndExplicitUpdates(final String extension, final boolean hsql) throws Exception {
		final var database = hsql ? TestDatabase.hsql() : TestDatabase.h2();
		try {
			final var jdbc = client(database);
			jdbc.insert(new Employee(null, "A", "old", 7, "keep"));
			final var input = file(extension,
					"{\"code\":\"A\",\"deptId\":8}\n{\"code\":\"B\",\"dept_id\":9,\"Display\":\"Bee\"}\n",
					"- code: A\n  deptId: 8\n- code: B\n  dept_id: 9\n  Display: Bee\n");
			jdbc.importFile(input).into(Employee.class).mapColumn("Display", "name").matchKey("code")
					.updateColumns("name").merge();
			assertEquals("old", employee(jdbc, "A").getName());
			assertEquals(7, employee(jdbc, "A").getDeptId());
			assertEquals("Bee", employee(jdbc, "B").getName());
			assertEquals(9, employee(jdbc, "B").getDeptId());
			assertEquals("keep", employee(jdbc, "A").getNote());
		} finally {
			database.shutdown();
		}
	}

	@ParameterizedTest
	@CsvSource({ "jsonl,false", "yaml,false", "jsonl,true", "yaml,true" })
	void validationCatchesLateUnknownRequiredReadOnlyAndCrossShapeDuplicateKeys(final String extension,
			final boolean hsql) throws Exception {
		final var database = hsql ? TestDatabase.hsql() : TestDatabase.h2();
		try {
			final var jdbc = client(database);
			for (final var suffix : List.of("unknown", "missing", "readonly", "duplicate")) {
				final String json = switch (suffix) {
				case "unknown" -> "{\"code\":\"B\",\"unexpected\":1}";
				case "missing" -> "{\"name\":\"missing key\"}";
				case "readonly" -> "{\"code\":\"B\",\"id\":123}";
				default -> "{\"code\":\"A\",\"name\":\"duplicate\"}";
				};
				final String yaml = switch (suffix) {
				case "unknown" -> "- code: B\n  unexpected: 1\n";
				case "missing" -> "- name: missing key\n";
				case "readonly" -> "- code: B\n  id: 123\n";
				default -> "- code: A\n  name: duplicate\n";
				};
				final var input = file(extension, "{\"code\":\"A\"}\n" + json, "- code: A\n" + yaml);
				final var settings = jdbc.importFile(input).into(Employee.class).matchKey("code");
				final var report = settings.validate(ImportOperation.MERGE);
				assertFalse(report.isValid(), suffix);
				assertEquals(2, report.getErrors().getFirst().line(), suffix);
				final var expected = switch (suffix) {
				case "unknown" -> ImportError.Code.UNKNOWN_COLUMN;
				case "missing" -> ImportError.Code.MISSING_COLUMN;
				case "readonly" -> ImportError.Code.READ_ONLY_COLUMN;
				default -> ImportError.Code.DUPLICATE_KEY;
				};
				assertEquals(expected, report.getErrors().getFirst().code(), suffix);
				assertThrows(ImportValidationException.class, settings::merge);
				assertTrue(jdbc.sql("SELECT * FROM \"employee\"").query(Employee.class).list().isEmpty());
			}
		} finally {
			database.shutdown();
		}
	}

	@ParameterizedTest
	@CsvSource({ "jsonl,false", "yaml,false", "jsonl,true", "yaml,true" })
	void jdbcFailureRollsBackEarlierShapesAndCallerOwnsJoinedTransaction(final String extension, final boolean hsql)
			throws Exception {
		final var database = hsql ? TestDatabase.hsql() : TestDatabase.h2();
		try {
			final var jdbc = client(database);
			final var bad = file(extension, "{\"code\":\"A\"}\n{\"code\":\"A\",\"name\":\"duplicate unique\"}\n",
					"- code: A\n- code: A\n  name: duplicate unique\n");
			final var failure = assertThrows(ImportException.class,
					() -> jdbc.importFile(bad).into(Employee.class).insert());
			assertEquals(TransactionOutcome.ROLLED_BACK, failure.getResult().getTransactionOutcome());
			assertTrue(jdbc.sql("SELECT * FROM \"employee\"").query(Employee.class).list().isEmpty());
			final var good = file(extension, "{\"code\":\"B\"}\n{\"code\":\"C\",\"name\":\"see\"}\n",
					"- code: B\n- code: C\n  name: see\n");
			assertThrows(IllegalStateException.class, () -> jdbc.inTransaction(tx -> {
				assertEquals(TransactionOutcome.PENDING,
						tx.importFile(good).into(Employee.class).insert().getTransactionOutcome());
				throw new IllegalStateException("rollback");
			}));
			assertTrue(jdbc.sql("SELECT * FROM \"employee\"").query(Employee.class).list().isEmpty());
		} finally {
			database.shutdown();
		}
	}

	public record AllDefaults(Long id, String note) {
	}

	@ParameterizedTest
	@CsvSource({ "jsonl", "yaml" })
	void changedContentsAreDetectedBeforeCommitAcrossColumnShapes(final String extension) throws Exception {
		final var database = TestDatabase.h2();
		try {
			final var base = client(database);
			final var path = file(extension, "{\"code\":\"A\"}\n", "- code: A\n");
			final var delegate = ConnectionProvider.of(database);
			final var writes = new java.util.concurrent.atomic.AtomicInteger();
			final var provider = new ConnectionProvider() {
				@Override
				public ConnectionLease acquire() throws java.sql.SQLException {
					return delegate.acquire();
				}

				@Override
				public ConnectionLease acquireForWrite() throws java.sql.SQLException {
					if (writes.incrementAndGet() == 2) {
						try {
							file(extension, "{\"code\":\"B\"}\n{\"code\":\"C\",\"name\":\"new shape\"}\n",
									"- code: B\n- code: C\n  name: new shape\n");
						} catch (final Exception e) {
							throw new java.sql.SQLException(e);
						}
					}
					return delegate.acquireForWrite();
				}
			};
			final var changing = SqlappJdbcClient.builder(provider).schema(WriteFixture.catalog())
					.register(Employee.class).build();
			final var failure = assertThrows(ImportException.class,
					() -> changing.importFile(path).into(Employee.class).insert());
			assertEquals(ImportException.Reason.FILE_CHANGED, failure.getReason());
			assertEquals(TransactionOutcome.ROLLED_BACK, failure.getResult().getTransactionOutcome());
			assertTrue(base.sql("SELECT * FROM \"employee\"").query(Employee.class).list().isEmpty());
		} finally {
			database.shutdown();
		}
	}

	@ParameterizedTest
	@CsvSource({ "jsonl,false", "yaml,false", "jsonl,true", "yaml,true" })
	void emptyInputsAndDefaultOnlyRecordsUseTheSchema(final String extension, final boolean hsql) throws Exception {
		final var database = hsql ? TestDatabase.hsql() : TestDatabase.h2();
		try {
			final var catalog = WriteFixture.catalog();
			final var table = new Table("all_defaults");
			table.getColumns().add(new Column("id").setDataType(DataType.BIGINT).setIdentity(true).setNotNull(true));
			table.getColumns()
					.add(new Column("note").setDataType(DataType.VARCHAR).setLength(20).setDefaultValue("'generated'"));
			table.setPrimaryKey("pk_defaults", table.getColumns().get("id"));
			catalog.getSchemas().getFirst().getTables().add(table);
			final var jdbc = SqlappJdbcClient.builder(database).schema(catalog)
					.register(Employee.class, AllDefaults.class).build();
			WriteFixture.create(database, jdbc.dialect(), catalog);
			final var empty = file(extension, "", "[]\n");
			assertEquals(0, jdbc.importFile(empty).into(Employee.class).insert().getReadRows());
			final var records = file(extension, "{}\n{\"note\":null}\n{}\n", "- {}\n- note: null\n- {}\n");
			assertEquals(3, jdbc.importFile(records).into(AllDefaults.class).insert().getReadRows());
			final var rows = jdbc.sql("SELECT * FROM \"all_defaults\" ORDER BY \"id\"").query(AllDefaults.class).list();
			assertEquals("generated", rows.get(0).note());
			assertNull(rows.get(1).note());
			assertEquals("generated", rows.get(2).note());
			assertThrows(ImportException.class,
					() -> jdbc.importFile(records).into(AllDefaults.class).staging(StagingMode.REQUIRED).insert());
		} finally {
			database.shutdown();
		}
	}
}
