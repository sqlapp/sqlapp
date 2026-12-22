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

import java.io.IOException;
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

/** Multi-file and directory import tests across tabular and object formats. */
class MultiFileImportTest {

	@TempDir
	Path root;
	TestDatabase database;
	SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		final Catalog catalog = WriteFixture.catalog();
		WriteFixture.create(database, SqlappJdbcClient.builder(database).build().dialect(), catalog);
		jdbc = SqlappJdbcClient.builder(database).schema(catalog).register(Employee.class, OrderLine.class).build();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
	}

	private Path write(final String relativePath, final String content) throws IOException {
		final Path file = root.resolve(relativePath);
		Files.createDirectories(file.getParent());
		return Files.writeString(file, content, StandardCharsets.UTF_8);
	}

	private String employees() {
		return String.join("\n", jdbc.sql("SELECT * FROM \"employee\" ORDER BY \"code\"").query(Employee.class).list()
				.stream().map(e -> e.getCode() + "|" + e.getName() + "|" + e.getDeptId() + "|" + e.getNote()).toList());
	}

	// ---- importFiles -----------------------------------------------------------

	@Test
	void importFilesInsertMergeAndUpdate() throws Exception {
		final Path p1 = write("part1.csv", "code,name\nA,alpha\nB,beta\n");
		final Path p2 = write("part2.csv", "code,name\nC,gamma\n");

		final ImportResult inserted = jdbc.importFiles(p1, p2).into(Employee.class).insert();
		assertEquals("A|alpha|null|n/a\nB|beta|null|n/a\nC|gamma|null|n/a", employees());
		assertEquals(3, inserted.getReadRows());
		assertEquals(3, inserted.getAffectedRows().getAsLong());
		assertEquals(List.of("part1.csv", "part2.csv"), inserted.getFiles());
		assertEquals(TransactionOutcome.COMMITTED, inserted.getTransactionOutcome());

		final Path u1 = write("upd1.csv", "code,name\nA,alpha2\n");
		final Path u2 = write("upd2.csv", "code,name\nD,delta\n");
		final ImportResult merged = jdbc.importFiles(List.of(u1, u2)).into(Employee.class).matchKey("code").merge();
		assertEquals("A|alpha2|null|n/a\nB|beta|null|n/a\nC|gamma|null|n/a\nD|delta|null|n/a", employees());
		assertEquals(2, merged.getReadRows());
		assertEquals(List.of("upd1.csv", "upd2.csv"), merged.getFiles());

		final Path m1 = write("mod1.csv", "code,note\nB,updated-b\n");
		final Path m2 = write("mod2.csv", "code,note\nC,updated-c\n");
		final ImportResult updated = jdbc.importFiles(m1, m2).into(Employee.class).matchKey("code").update();
		assertEquals("A|alpha2|null|n/a\nB|beta|null|updated-b\nC|gamma|null|updated-c\nD|delta|null|n/a", employees());
		assertEquals(2, updated.getAffectedRows().getAsLong());
	}

	@Test
	void importFilesSupportsDifferentColumnOrderAndHeaderOnlyFile() throws Exception {
		final Path p1 = write("part1.csv", "code,name\nA,alpha\n");
		final Path p2 = write("part2.csv", "NAME,CODE\nbeta,B\n");
		final Path p3 = write("part3.csv", "code,name\n");

		final ImportResult result = jdbc.importFiles(p1, p2, p3).into(Employee.class).insert();
		assertEquals("A|alpha|null|n/a\nB|beta|null|n/a", employees());
		assertEquals(2, result.getReadRows());
		assertEquals(List.of("part1.csv", "part2.csv", "part3.csv"), result.getFiles());
	}

	@Test
	void importFilesRejectsMismatchedColumnSetsBeforeWrite() throws Exception {
		final Path p1 = write("part1.csv", "code,name\nA,alpha\n");
		final Path p2 = write("part2.csv", "code,name,note\nB,beta,memo\n");

		final ImportReport report = jdbc.importFiles(p1, p2).into(Employee.class).validate(ImportOperation.INSERT);
		assertFalse(report.isValid());
		assertEquals(List.of("part1.csv", "part2.csv"), report.getFiles());
		assertEquals(1, report.getErrors().size());
		assertEquals("part2.csv", report.getErrors().get(0).file());
		assertEquals(ImportError.Code.UNKNOWN_COLUMN, report.getErrors().get(0).code());
		assertEquals("note", report.getErrors().get(0).column());

		assertThrows(ImportValidationException.class, () -> jdbc.importFiles(p1, p2).into(Employee.class).insert());
		assertEquals("", employees());
	}

	@Test
	void importFilesDetectsCrossFileDuplicateKeysAndWritesNothing() throws Exception {
		final Path p1 = write("part1.csv", "code,name\nA,alpha\nB,beta\n");
		final Path p2 = write("part2.csv", "code,name\nC,gamma\nB,beta-dup\n");

		final ImportReport report = jdbc.importFiles(p1, p2).into(Employee.class).matchKey("code")
				.validate(ImportOperation.MERGE);
		assertFalse(report.isValid());
		assertTrue(report.isComplete());
		assertEquals(4, report.getReadRows());
		assertEquals(1, report.getErrors().size());
		final ImportError error = report.getErrors().get(0);
		assertEquals("part2.csv", error.file());
		assertEquals(3, error.line());
		assertEquals(ImportError.Code.DUPLICATE_KEY, error.code());
		assertTrue(error.detail().contains("part1.csv"), error.detail());
		assertTrue(error.detail().contains("line 3"), error.detail());

		assertThrows(ImportValidationException.class,
				() -> jdbc.importFiles(p1, p2).into(Employee.class).matchKey("code").merge());
		assertEquals("", employees());
	}

	@Test
	void importFilesRollsBackAllFilesOnSqlFailureInSecondFile() throws Exception {
		// Pre-insert B so INSERT fails on the second file due to unique constraint on
		// code.
		jdbc.insert(new Employee(null, "B", "existing", 1, "keep"));
		final Path p1 = write("part1.csv", "code,name\nA,alpha\n");
		final Path p2 = write("part2.csv", "code,name\nB,conflict\n");

		final ImportException e = assertThrows(ImportException.class,
				() -> jdbc.importFiles(p1, p2).into(Employee.class).insert());
		assertEquals(ImportException.Reason.EXECUTION_FAILED, e.getReason());
		assertEquals(TransactionOutcome.ROLLED_BACK, e.getResult().getTransactionOutcome());
		// Row A from part1.csv must be rolled back too.
		assertEquals("B|existing|1|keep", employees());
	}

	@Test
	void importFilesJoinsTransactionAndRollsBackOnOuterFailure() throws Exception {
		final Path p1 = write("part1.csv", "code,name\nA,alpha\n");
		final Path p2 = write("part2.csv", "code,name\nB,beta\n");

		assertThrows(IllegalStateException.class, () -> jdbc.inTransaction(tx -> {
			final ImportResult result = tx.importFiles(p1, p2).into(Employee.class).insert();
			assertEquals(TransactionOutcome.PENDING, result.getTransactionOutcome());
			throw new IllegalStateException("abort");
		}));
		assertEquals("", employees());
	}

	@Test
	void importFilesStopsAtMaxErrorsAcrossFiles() throws Exception {
		final Path p1 = write("part1.csv", "code,dept_id\nA,not-an-int\n");
		final Path p2 = write("part2.csv", "code,dept_id\nB,also-bad\nC,still-bad\n");

		final ImportReport report = jdbc.importFiles(p1, p2).into(Employee.class).maxErrors(2)
				.validate(ImportOperation.INSERT);
		assertFalse(report.isComplete());
		assertEquals(2, report.getErrors().size());
		assertEquals("part1.csv", report.getErrors().get(0).file());
		assertEquals("part2.csv", report.getErrors().get(1).file());
	}

	@Test
	void importFilesDisambiguatesDuplicateFileNamesInDifferentFolders() throws Exception {
		final Path p1 = write("dir1/data.csv", "code,name\nA,alpha\n");
		final Path p2 = write("dir2/data.csv", "code,name\nA,dup\n");

		final ImportReport report = jdbc.importFiles(p1, p2).into(Employee.class).matchKey("code")
				.validate(ImportOperation.MERGE);
		assertFalse(report.isValid());
		assertEquals(List.of(p1.toString(), p2.toString()), report.getFiles());
		assertEquals(p2.toString(), report.getErrors().get(0).file());
	}

	// ---- importDirectory -------------------------------------------------------

	@Test
	void importDirectoryDefaultIsNonRecursiveAndSortedAscending() throws Exception {
		write("batch/02_second.csv", "code,name\nB,beta\n");
		write("batch/01_first.csv", "code,name\nA,alpha\n");
		write("batch/sub/03_nested.csv", "code,name\nC,gamma\n");

		final ImportResult result = jdbc.importDirectory(root.resolve("batch")).into(Employee.class).insert();
		assertEquals("A|alpha|null|n/a\nB|beta|null|n/a", employees());
		assertEquals(List.of("01_first.csv", "02_second.csv"), result.getFiles());
		assertEquals(2, result.getReadRows());
	}

	@Test
	void importDirectoryRecursiveIncludesSubdirectoriesWithRelativeLabels() throws Exception {
		write("batch/01_root.csv", "code,name\nA,alpha\n");
		write("batch/sub/02_child.csv", "code,name\nB,beta\n");
		write("batch/sub/deep/03_leaf.csv", "code,name\nC,gamma\n");

		final ImportResult result = jdbc.importDirectory(root.resolve("batch")).recursive().into(Employee.class)
				.insert();
		assertEquals("A|alpha|null|n/a\nB|beta|null|n/a\nC|gamma|null|n/a", employees());
		assertEquals(List.of("01_root.csv", "sub/02_child.csv", "sub/deep/03_leaf.csv"), result.getFiles());
		assertEquals(3, result.getReadRows());
	}

	@Test
	void importDirectoryGlobFiltersByNameAndRelativePath() throws Exception {
		write("mixed/a.csv", "code,name\nA,alpha\n");
		write("mixed/b.csv", "code,name\nB,beta\n");
		write("mixed/notes.txt", "ignore me");
		write("mixed/2026/c.csv", "code,name\nC,gamma\n");
		write("mixed/2025/d.csv", "code,name\nD,delta\n");

		final ImportResult topCsv = jdbc.importDirectory(root.resolve("mixed")).glob("*.csv").into(Employee.class)
				.insert();
		assertEquals("A|alpha|null|n/a\nB|beta|null|n/a", employees());
		assertEquals(List.of("a.csv", "b.csv"), topCsv.getFiles());

		final ImportResult only2026 = jdbc.importDirectory(root.resolve("mixed")).recursive().glob("2026/*.csv")
				.into(Employee.class).insert();
		assertEquals("A|alpha|null|n/a\nB|beta|null|n/a\nC|gamma|null|n/a", employees());
		assertEquals(List.of("2026/c.csv"), only2026.getFiles());
	}

	@Test
	void importDirectoryWithExplicitFormatReadsExtensionlessFiles() throws Exception {
		write("raw/part-0001", "code,name\nA,alpha\n");
		write("raw/part-0002", "code,name\nB,beta\n");

		final ImportResult result = jdbc.importDirectory(root.resolve("raw")).format(ImportFormat.CSV)
				.into(Employee.class).insert();
		assertEquals("A|alpha|null|n/a\nB|beta|null|n/a", employees());
		assertEquals(List.of("part-0001", "part-0002"), result.getFiles());
	}

	@Test
	void importDirectoryAndFilesRejectInvalidInputs() throws Exception {
		final Path dir = root.resolve("empty");
		Files.createDirectories(dir);
		final Path csv = write("single.csv", "code,name\nA,alpha\n");

		// Empty directory
		final ImportException emptyEx = assertThrows(ImportException.class,
				() -> jdbc.importDirectory(dir).into(Employee.class).insert());
		assertEquals(ImportException.Reason.FILE, emptyEx.getReason());

		// Non-existent directory
		final ImportException missingEx = assertThrows(ImportException.class,
				() -> jdbc.importDirectory(root.resolve("nope")).into(Employee.class).insert());
		assertEquals(ImportException.Reason.FILE, missingEx.getReason());

		// File passed to importDirectory
		final ImportException fileToDir = assertThrows(ImportException.class,
				() -> jdbc.importDirectory(csv).into(Employee.class).insert());
		assertEquals(ImportException.Reason.FILE, fileToDir.getReason());

		// Directory passed to importFile or importFiles
		final ImportException dirToFile = assertThrows(ImportException.class,
				() -> jdbc.importFile(dir).into(Employee.class).insert());
		assertEquals(ImportException.Reason.FILE, dirToFile.getReason());
		final ImportException dirToFiles = assertThrows(ImportException.class,
				() -> jdbc.importFiles(csv, dir).into(Employee.class).insert());
		assertEquals(ImportException.Reason.FILE, dirToFiles.getReason());

		// Empty file list
		assertThrows(IllegalArgumentException.class, () -> jdbc.importFiles());
		assertThrows(IllegalArgumentException.class, () -> jdbc.importFiles(List.of()));

		// Directory options rejected on importFile / importFiles
		assertThrows(IllegalArgumentException.class, () -> jdbc.importFile(csv).recursive());
		assertThrows(IllegalArgumentException.class, () -> jdbc.importFile(csv).glob("*.csv"));
		assertThrows(IllegalArgumentException.class, () -> jdbc.importFiles(csv).recursive());
		assertThrows(IllegalArgumentException.class, () -> jdbc.importFiles(csv).glob("*.csv"));

		// Mixed formats without glob or format
		final Path tsv = write("mixed_fmt/b.tsv", "code\tname\nB\tbeta\n");
		write("mixed_fmt/a.csv", "code,name\nA,alpha\n");
		assertThrows(IllegalArgumentException.class,
				() -> jdbc.importDirectory(root.resolve("mixed_fmt")).into(Employee.class).insert());
		assertThrows(IllegalArgumentException.class, () -> jdbc.importFiles(csv, tsv).into(Employee.class).insert());
	}

	// ---- JSONL / YAML multi-file -----------------------------------------------

	@Test
	void importDirectoryJsonlSupportsSparseFieldsAndCrossFileDuplicateDetection() throws Exception {
		write("json/01.jsonl", "{\"code\":\"A\",\"name\":\"alpha\"}\n");
		write("json/02.jsonl", "{\"code\":\"B\",\"note\":\"custom\"}\n");

		final ImportResult result = jdbc.importDirectory(root.resolve("json")).into(Employee.class).insert();
		assertEquals("A|alpha|null|n/a\nB|null|null|custom", employees());
		assertEquals(2, result.getReadRows());
		assertEquals(List.of("01.jsonl", "02.jsonl"), result.getFiles());
		assertEquals(List.of("code", "name", "note"), result.getWrittenColumns());

		// Duplicate key across JSONL files
		write("json_dup/01.jsonl", "{\"code\":\"X\",\"name\":\"one\"}\n");
		write("json_dup/02.jsonl", "{\"code\":\"X\",\"name\":\"two\"}\n");
		final ImportReport report = jdbc.importDirectory(root.resolve("json_dup")).into(Employee.class).matchKey("code")
				.validate(ImportOperation.MERGE);
		assertFalse(report.isValid());
		assertEquals("02.jsonl", report.getErrors().get(0).file());
		assertEquals(ImportError.Code.DUPLICATE_KEY, report.getErrors().get(0).code());
		assertTrue(report.getErrors().get(0).detail().contains("01.jsonl"));
	}

	@Test
	void importDirectoryYamlAcceptsBothYamlAndYmlAndCrossFileMapColumn() throws Exception {
		write("yml/01.yaml", "- code: A\n  name: alpha\n");
		write("yml/02.yml", "- code: B\n  memo: from-yml\n");

		final ImportResult result = jdbc.importDirectory(root.resolve("yml")).into(Employee.class)
				.mapColumn("memo", "note").insert();
		assertEquals("A|alpha|null|n/a\nB|null|null|from-yml", employees());
		assertEquals(List.of("01.yaml", "02.yml"), result.getFiles());
	}

	// ---- Staging route with multiple files -------------------------------------

	@Test
	void importFilesThroughStagingRoute() throws Exception {
		final StagingH2 dialect = new StagingH2();
		final Catalog catalog = WriteFixture.catalog();
		final SqlappJdbcClient stagedJdbc = SqlappJdbcClient.builder(database).dialect(dialect).schema(catalog)
				.register(Employee.class).build();

		stagedJdbc.insert(new Employee(null, "A", "old", 1, "keep"));
		final Path p1 = write("stg1.csv", "code,name\nA,new-a\nB,b\n");
		final Path p2 = write("stg2.csv", "code,name\nC,c\n");

		final ImportResult result = stagedJdbc.importFiles(p1, p2).into(Employee.class).matchKey("code")
				.staging(StagingMode.REQUIRED).merge();
		assertEquals(ImportRoute.STAGING, result.getRoute());
		assertEquals(3, result.getReadRows());
		assertEquals(List.of("stg1.csv", "stg2.csv"), result.getFiles());
		assertEquals("A|new-a|1|keep\nB|b|null|n/a\nC|c|null|n/a", employees());
	}
}
