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

package com.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.jdbc.client.WriteEntities.Employee;
import com.sqlapp.jdbc.client.WriteEntities.OrderLine;

/** Behavior of a file import that is the same on every route. */
abstract class AbstractFileImportTest {

	@TempDir
	Path directory;
	TestDatabase database;
	SqlappJdbcClient jdbc;

	abstract TestDatabase open() throws Exception;

	abstract ImportRoute upsertRoute();

	SqlappJdbcClient.Builder builder() {
		return SqlappJdbcClient.builder(database);
	}

	@BeforeEach
	void setUp() throws Exception {
		database = open();
		final Catalog catalog = WriteFixture.catalog();
		WriteFixture.create(database, builder().build().dialect(), catalog);
		jdbc = builder().schema(catalog).register(Employee.class, OrderLine.class).build();
		database.events.clear();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.failing.clear();
		database.shutdown();
	}

	Path file(final String name, final String text) {
		try {
			return Files.writeString(directory.resolve(name), text, StandardCharsets.UTF_8);
		} catch (final java.io.IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
	}

	FileImport employees(final String csv) {
		return jdbc.importFile(file("employee.csv", csv)).into(Employee.class);
	}

	String employees() {
		return String.join("\n", jdbc.sql("SELECT * FROM \"employee\" ORDER BY \"code\"").query(Employee.class).list()
				.stream().map(e -> e.getCode() + "|" + e.getName() + "|" + e.getDeptId() + "|" + e.getNote()).toList());
	}

	Employee employee(final String code) {
		return jdbc.sql("SELECT * FROM \"employee\" WHERE \"code\" = /*code*/''").param("code", code)
				.query(Employee.class).single();
	}

	private static List<ImportError.Code> codes(final ImportReport report) {
		return report.getErrors().stream().map(ImportError::code).toList();
	}

	ImportReport invalid(final FileImport settings, final ImportOperation operation) {
		final ImportReport report = settings.validate(operation);
		final ImportValidationException e = assertThrows(ImportValidationException.class, () -> {
			switch (operation) {
			case INSERT -> settings.insert();
			case UPDATE -> settings.update();
			case MERGE -> settings.merge();
			}
		});
		assertEquals(report.getErrors(), e.getReport().getErrors());
		return report;
	}

	// ---- columns
	// ---------------------------------------------------------------------

	@Test
	void insertDistinguishesMissingNullAndEmpty() throws Exception {
		final ImportResult result = employees("code,name\nA,\nB,\"\"\n").insert();
		assertEquals("A|null|null|n/a\nB||null|n/a", employees());
		assertEquals(2, result.getReadRows());
		assertEquals(2, result.getAffectedRows().getAsLong());
		assertEquals(TransactionOutcome.COMMITTED, result.getTransactionOutcome());
		assertEquals(List.of("code", "name"), result.getWrittenColumns());
		assertEquals(List.of("id", "dept_id", "note"), result.getMissingColumns());
		// NULL in the file is stored and does not become the default.
		employees("code,note\nC,\n").insert();
		assertEquals(null, employee("C").getNote());
	}

	@Test
	void mergeKeepsMissingColumnsAndPrimaryKey() throws Exception {
		jdbc.insert(new Employee(null, "A", "old", 7, "keep"));
		final Long id = employee("A").getId();
		final ImportResult result = employees("id,code,name\n900,A,new\n901,B,b\n").keepIdentity().matchKey("code")
				.merge();
		assertEquals("A|new|7|keep\nB|b|null|n/a", employees());
		assertEquals(id, employee("A").getId());
		assertEquals(901L, employee("B").getId());
		assertEquals(upsertRoute(), result.getRoute());
		assertEquals(List.of("id"), result.getInsertOnlyColumns());
		assertEquals(List.of("code"), result.getMatchKey());
		assertEquals(2, result.getReadRows());
	}

	@Test
	void mergeWithOnlyKeyAndInsertOnlyColumnsChangesNoExistingRow() throws Exception {
		jdbc.insert(new Employee(null, "A", "old", 7, "keep"));
		employees("id,code\n900,A\n901,B\n").keepIdentity().matchKey("code").merge();
		assertEquals("A|old|7|keep\nB|null|null|n/a", employees());
	}

	@Test
	void updateColumnsLimitsTheUpdateNotTheInsert() throws Exception {
		jdbc.insert(new Employee(null, "A", "old", 7, "keep"));
		employees("code,name,note\nA,new,changed\nB,b,x\n").matchKey("code").updateColumns("note").merge();
		assertEquals("A|old|7|changed\nB|b|null|x", employees());
	}

	@Test
	void updateChangesMatchingRowsOnly() throws Exception {
		jdbc.insert(new Employee(null, "A", "old", 7, "keep"));
		final ImportResult result = employees("code,name\nA,\nX,x\n").matchKey("code").update();
		assertEquals("A|null|7|keep", employees());
		assertEquals(2, result.getReadRows());
		assertEquals(1, result.getAffectedRows().getAsLong());
		// An identity primary key can be matched without keepIdentity.
		employees("id,name\n" + employee("A").getId() + ",byId\n").update();
		assertEquals("A|byId|7|keep", employees());
	}

	@Test
	void compositeKeyIsMerged() throws Exception {
		jdbc.insert(new OrderLine(1, 1, "old", 1));
		jdbc.importFile(file("lines.tsv", "orderId\tlineNo\titem\tqty\n1\t1\tnew\t2\n1\t2\tsecond\t\n"))
				.into(OrderLine.class).merge();
		assertEquals(List.of(new OrderLine(1, 1, "new", 2), new OrderLine(1, 2, "second", null)),
				jdbc.sql("SELECT * FROM \"order_line\" ORDER BY \"line_no\"").query(OrderLine.class).list());
	}

	@Test
	void primaryKeyIsNeverUpdated() throws Exception {
		final ImportReport report = invalid(employees("id,code,name\n1,A,a\n").matchKey("code"),
				ImportOperation.UPDATE);
		assertEquals(List.of(ImportError.Code.READ_ONLY_COLUMN), codes(report));
		assertThrows(ImportException.class,
				() -> employees("id,code\n1,A\n").matchKey("code").updateColumns("id").merge());
	}

	@Test
	void headerProblemsAreReportedBeforeRecords() throws Exception {
		final ImportReport report = invalid(employees("CODE,Code,unknown,\nA,B,C,D\n"), ImportOperation.INSERT);
		assertEquals(List.of(ImportError.Code.DUPLICATE_COLUMN, ImportError.Code.UNKNOWN_COLUMN,
				ImportError.Code.UNKNOWN_COLUMN), codes(report));
		assertEquals(0, report.getReadRows());
		assertFalse(report.isComplete());
		assertEquals(List.of(ImportError.Code.READ_ONLY_COLUMN),
				codes(invalid(employees("id,code\n1,A\n"), ImportOperation.INSERT)));
		assertEquals(List.of(ImportError.Code.MALFORMED), codes(invalid(employees(""), ImportOperation.INSERT)));
		assertEquals(List.of(ImportError.Code.MISSING_COLUMN),
				codes(invalid(employees("name\na\n"), ImportOperation.INSERT)));
		// Only the match key is needed to update.
		assertTrue(employees("id,name\n1,a\n").validate(ImportOperation.UPDATE).isValid());
		assertFalse(employees("name\na\n").validate(ImportOperation.UPDATE).isValid());
		assertFalse(employees("code\nA\n").matchKey("code").validate(ImportOperation.UPDATE).isValid());
	}

	@Test
	void headersAreMappedAndIgnored() throws Exception {
		employees("Item code, Name ,memo\nA,a,x\n").mapColumn("item code", "code").ignoreColumns("MEMO").insert();
		assertEquals("A|a|null|n/a", employees());
		assertEquals(List.of(ImportError.Code.MISSING_COLUMN),
				codes(employees("code\nB\n").mapColumn("absent", "name").validate(ImportOperation.INSERT)));
		assertThrows(IllegalArgumentException.class, () -> employees("code\nB\n").rtrim("nothing").insert());
		assertThrows(IllegalArgumentException.class,
				() -> employees("dept_id\n1\n").rtrim("deptId").emptyToNull("dept_id").insert());
	}

	// ---- reading
	// -----------------------------------------------------------------------

	@Test
	void recordsAreCheckedWithPhysicalLines() throws Exception {
		final ImportReport report = invalid(
				employees("code,name,deptId\r\nA,\"two\r\nlines\",1\r\n\r\nB,short\r\nC,x,12abc\r\n"),
				ImportOperation.INSERT);
		assertEquals(List.of(ImportError.Code.FIELD_COUNT, ImportError.Code.INVALID_VALUE), codes(report));
		assertEquals(List.of(5L, 6L), report.getErrors().stream().map(ImportError::line).toList());
		assertEquals(3, report.getReadRows());
		assertTrue(report.isComplete());
		final ImportError error = report.getErrors().get(1);
		assertEquals("12abc", error.value());
		assertEquals("dept_id", error.column());
		assertFalse(error.toString().contains("12abc"));
		assertEquals("", employees());
	}

	@Test
	void tsvIsLoadedUnchanged() throws Exception {
		jdbc.importFile(file("e.tsv", "\uFEFFcode\tname\tnote\n#1\t a \t\"q\"\n#2\tx\\ty\\\\\t\n")).into(Employee.class)
				.insert();
		assertEquals("#1| a |null|\"q\"\n#2|x\ty\\|null|null", employees());
	}

	@Test
	void charsetIsStrict() throws Exception {
		final Charset charset = Charset.forName("windows-31j");
		final Path path = Files.write(directory.resolve("sjis.csv"), "code,name\nA,日本語\n".getBytes(charset));
		assertEquals(List.of(ImportError.Code.MALFORMED),
				codes(invalid(jdbc.importFile(path).into(Employee.class), ImportOperation.INSERT)));
		jdbc.importFile(path).charset("windows-31j").into(Employee.class).insert();
		assertEquals("A|日本語|null|n/a", employees());
	}

	// ---- normalization
	// --------------------------------------------------------------------

	@Test
	void normalizationHasAFixedOrder() throws Exception {
		employees("code,name,note\nA  ,old  ,  \nB\u3000,' ', \n").rtrim("code", "name", "note").emptyToNull("note")
				.replaceValues("name", java.util.Map.of("old", "new")).insert();
		// U+3000 stays, and a value that became empty by trimming is NULL.
		assertEquals("A|new|null|null\nB\u3000|' '|null|null", employees());
		employees("code\nC\u3000 \n").trimCharacters("code", " \u3000").rtrim("code").insert();
		assertEquals("C", employee("C").getCode());
	}

	@Test
	void duplicateKeysAreFoundAfterNormalization() throws Exception {
		final ImportReport report = invalid(employees("code,name\nA,1\nA ,2\n").rtrim("code").matchKey("code"),
				ImportOperation.MERGE);
		assertEquals(List.of(ImportError.Code.DUPLICATE_KEY), codes(report));
		assertTrue(report.getErrors().get(0).detail().contains("line 2"));
		assertTrue(employees("code,name\nA,1\nA ,2\n").matchKey("code").validate(ImportOperation.MERGE).isValid());
		assertEquals(List.of(ImportError.Code.NULL_VALUE), codes(
				invalid(employees("code,name\n-,1\n").nullIf("code", "-").matchKey("code"), ImportOperation.MERGE)));
	}

	@Test
	void errorLimitMakesTheReportIncomplete() throws Exception {
		final ImportReport report = invalid(employees("code,deptId\nA,x\nB,y\nC,z\nD,4\n").maxErrors(2),
				ImportOperation.INSERT);
		assertEquals(2, report.getErrors().size());
		assertEquals(2, report.getReadRows());
		assertFalse(report.isComplete());
		assertEquals("", employees());
	}

	// ---- transactions
	// ------------------------------------------------------------------------

	private String manyThenFailing() {
		final StringBuilder csv = new StringBuilder("id,code\n");
		for (int i = 1; i <= 1500; i++) {
			csv.append(i).append(",C").append(i).append('\n');
		}
		// The code is unique only in the database, so validation does not find this.
		return csv.append("1501,C1\n").toString();
	}

	@Test
	void aLateFailureLeavesNoRow() throws Exception {
		final ImportException e = assertThrows(ImportException.class,
				() -> employees(manyThenFailing()).keepIdentity().insert());
		assertEquals(ImportException.Reason.EXECUTION_FAILED, e.getReason());
		assertEquals(TransactionOutcome.ROLLED_BACK, e.getResult().getTransactionOutcome());
		assertEquals("", employees());
		assertThrows(ImportException.class, () -> employees(manyThenFailing()).keepIdentity().merge());
		assertEquals("", employees());
	}

	@Test
	void joinsTheSurroundingTransaction() throws Exception {
		assertThrows(IllegalStateException.class, () -> jdbc.inTransaction(tx -> {
			final ImportResult result = tx.importFile(file("j.csv", "code\nA\n")).into(Employee.class).matchKey("code")
					.merge();
			assertEquals(TransactionOutcome.PENDING, result.getTransactionOutcome());
			throw new IllegalStateException("roll back");
		}));
		assertEquals("", employees());
		// A failure that the callback hides must not be committed.
		assertThrows(SqlappJdbcException.class, () -> jdbc.inTransaction(tx -> {
			tx.insert(new Employee(null, "Z", "z", null, null));
			final ImportException e = assertThrows(ImportException.class,
					() -> tx.importFile(file("k.csv", "code\nA\nZ\n")).into(Employee.class).insert());
			assertEquals(TransactionOutcome.PENDING, e.getResult().getTransactionOutcome());
			return null;
		}));
		assertEquals("", employees());
		assertThrows(ImportException.class, () -> jdbc.inTransaction(tx -> tx.importFile(file("l.csv", "code\nA\n"))
				.into(Employee.class).matchKey("code").stagingCommitRows(10).merge()));
	}

	@Test
	void aFailingCommitIsUnknown() throws Exception {
		final FileImport settings = employees("code\nA\n");
		database.failing.add("commit");
		database.events.clear();
		final ImportException e = assertThrows(ImportException.class, settings::insert);
		assertEquals(ImportException.Reason.COMMIT_FAILED, e.getReason());
		assertEquals(TransactionOutcome.UNKNOWN, e.getResult().getTransactionOutcome());
		assertEquals(List.of("commit", "abort", "close"),
				database.events.subList(database.events.size() - 3, database.events.size()));
	}

	@Test
	void aFailingRollbackIsUnknown() throws Exception {
		jdbc.insert(new Employee(null, "A", "a", null, null));
		final FileImport settings = employees("code\nB\nA\n");
		database.failing.add("rollback");
		database.events.clear();
		final ImportException e = assertThrows(ImportException.class, settings::insert);
		assertEquals(TransactionOutcome.UNKNOWN, e.getResult().getTransactionOutcome());
		assertEquals(List.of("rollback", "abort", "close"),
				database.events.subList(database.events.size() - 3, database.events.size()));
	}

	/** The columns are assigned before the records are validated. */
	@Test
	void aHeaderChangedBeforeTheValidationIsNotLoaded() throws Exception {
		for (final String text : List.of("name,code\nBob,B\n", "code\nB\n", "")) {
			final Path path = file("header.csv", "code,name\nA,a\n");
			final SqlappJdbcClient changing = builderOn(() -> {
				final var connection = database.getConnection();
				return (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
						new Class<?>[] { java.sql.Connection.class }, (proxy, method, args) -> {
							if (method.getName().equals("close")) {
								// The connection that read the header and selected the route.
								Files.writeString(path, text);
							}
							try {
								return method.invoke(connection, args);
							} catch (final java.lang.reflect.InvocationTargetException e) {
								throw e.getCause();
							}
						});
			}).schema(WriteFixture.catalog()).register(Employee.class).build();
			final ImportException e = assertThrows(ImportException.class,
					() -> changing.importFile(path).into(Employee.class).insert());
			assertEquals(ImportException.Reason.FILE_CHANGED, e.getReason(), e.getMessage());
			assertEquals("", employees());
		}
	}

	@Test
	void aChangedFileIsNotLoaded() throws Exception {
		final Path path = file("changing.csv", "code\nA\n");
		final int[] connections = { 0 };
		final SqlappJdbcClient changing = builderOn(() -> {
			if (++connections[0] == 2) {
				try {
					Files.writeString(path, "code\nB\n");
				} catch (final java.io.IOException e) {
					throw new java.io.UncheckedIOException(e);
				}
			}
			return database.getConnection();
		}).schema(WriteFixture.catalog()).register(Employee.class).build();
		final ImportException e = assertThrows(ImportException.class,
				() -> changing.importFile(path).into(Employee.class).insert());
		assertEquals(ImportException.Reason.FILE_CHANGED, e.getReason(), e.getMessage());
		assertEquals("", employees());
	}

	@FunctionalInterface
	interface Opening {
		java.sql.Connection open() throws java.sql.SQLException;
	}

	private SqlappJdbcClient.Builder builderOn(final Opening opening) {
		final var source = (javax.sql.DataSource) java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
				new Class<?>[] { javax.sql.DataSource.class }, (proxy, method, args) -> opening.open());
		return SqlappJdbcClient.builder(source).dialect(jdbc.dialect());
	}

	@Test
	void unsupportedCombinationsAreRefused() throws Exception {
		assertThrows(ImportException.class, () -> employees("code\nA\n").staging(StagingMode.REQUIRED).insert());
		assertThrows(ImportException.class, () -> employees("code\nA\n").stagingCommitRows(5).insert());
		assertThrows(ImportException.class, () -> employees("code\nA\n").matchKey("code").insert());
		assertThrows(ImportException.class, () -> employees("name\nA\n").matchKey("name").merge());
		final ImportException e = assertThrows(ImportException.class,
				() -> jdbc.importFile(directory.resolve("absent.csv")).into(Employee.class).insert());
		assertEquals(ImportException.Reason.FILE, e.getReason());
		assertThrows(IllegalArgumentException.class,
				() -> jdbc.importFile(directory.resolve("x.txt")).into(Employee.class).insert());
	}
}
