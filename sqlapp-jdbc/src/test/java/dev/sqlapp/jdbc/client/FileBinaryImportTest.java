/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.rowiterator.ParquetTableIO;
import dev.sqlapp.util.eval.mvel.MvelUtils;

class FileBinaryImportTest {
	@DbTable("binary_item")
	public record Item(Integer id, @DbColumn("content") byte[] payload, String note) {
	}

	@TempDir
	Path directory;
	TestDatabase database;
	SqlappJdbcClient jdbc;
	Path binary;

	TestDatabase open() throws Exception {
		return TestDatabase.h2();
	}

	@BeforeEach
	void setUp() throws Exception {
		database = open();
		final var catalog = WriteFixture.catalog();
		final var table = new Table("binary_item");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("content").setDataType(DataType.VARBINARY).setLength(8));
		table.getColumns().add(new Column("note").setDataType(DataType.VARCHAR).setLength(200));
		table.setPrimaryKey("pk_binary_item", table.getColumns().get("id"));
		catalog.getSchemas().get(0).getTables().add(table);
		jdbc = SqlappJdbcClient.builder(database).schema(catalog).register(Item.class).build();
		WriteFixture.create(database, jdbc.dialect(), catalog);
		binary = Files.write(directory.resolve("image.bin"), new byte[] { 0, (byte) 255, 7 });
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
	}

	private Path file(final String format, final String value) throws Exception {
		final String text = switch (format) {
		case "csv" -> "id,payload\n1," + value + "\n";
		case "tsv" -> "id\tpayload\n1\t" + value + "\n";
		case "jsonl" -> "{\"id\":1,\"payload\":\"" + value + "\"}\n";
		case "yaml" -> "- id: 1\n  payload: \"" + value + "\"\n";
		default -> throw new IllegalArgumentException(format);
		};
		return Files.writeString(directory.resolve("input." + format), text);
	}

	private Item item() {
		return jdbc.sql("SELECT * FROM \"binary_item\"").query(Item.class).single();
	}

	private long count() {
		return jdbc.sql("SELECT COUNT(*) FROM \"binary_item\"").query(Long.class).single();
	}

	@ParameterizedTest
	@ValueSource(strings = { "csv", "tsv", "jsonl", "yaml" })
	void readsBinaryFilesAndUsesExistingMergeUpdateSemantics(final String format) throws Exception {
		final var input = jdbc.importFile(file(format, "image.bin")).into(Item.class)
				.binaryFiles(directory, "payload");
		assertTrue(input.validate(ImportOperation.INSERT).isValid());
		input.insert();
		assertArrayEquals(Files.readAllBytes(binary), item().payload());
		Files.write(binary, new byte[] { 4 });
		assertDoesNotThrow(input::update, () -> database.preparedSql.toString());
		assertArrayEquals(new byte[] { 4 }, item().payload());
		Files.write(binary, new byte[0]);
		input.merge();
		assertArrayEquals(new byte[0], item().payload());
	}

	@ParameterizedTest
	@ValueSource(strings = { "csv", "jsonl", "yaml" })
	void evaluatesExistingMvelFileForms(final String format) throws Exception {
		for (final String expression : new String[] { "${new File(name)}", "${readFileAsBytes(name)}" }) {
			jdbc.sql("DELETE FROM \"binary_item\"").update();
			MvelUtils.setBasePath("previous");
			try {
				jdbc.importFile(file(format, expression)).into(Item.class).expressions(directory)
						.expressionVariables(Map.of("name", "image.bin")).insert();
				assertEquals("previous", MvelUtils.getBasePath());
			} finally {
				MvelUtils.setBasePath(null);
			}
			assertArrayEquals(Files.readAllBytes(binary), item().payload());
		}
	}

	@Test
	void leavesExpressionsLiteralByDefaultAndDoesNotEvaluateIgnoredColumns() throws Exception {
		final Path input = Files.writeString(directory.resolve("literal.csv"),
				"id,note,unused\n1,${new File('missing')},${1 / 0}\n");
		jdbc.importFile(input).into(Item.class).ignoreColumns("unused").insert();
		assertEquals("${new File('missing')}", item().note());
		jdbc.sql("DELETE FROM \"binary_item\"").update();
		jdbc.importFile(input).into(Item.class).ignoreColumns("unused", "note").expressions(directory).insert();
		assertNull(item().note());
	}

	@Test
	void reportsMissingOversizeAndEmptyPathsWithoutWrites() throws Exception {
		for (final String value : new String[] { "missing.bin", "image.bin", "\"\"" }) {
			final var input = jdbc.importFile(file("csv", value)).into(Item.class)
					.binaryFiles(directory, "content").maxFileBytes(2);
			final var report = input.validate(ImportOperation.INSERT);
			assertFalse(report.isValid());
			final var error = report.getErrors().getFirst();
			assertEquals(2, error.line());
			assertEquals("payload", error.header());
			assertEquals("content", error.column());
			assertThrows(ImportValidationException.class, input::insert);
			assertEquals(0, count());
		}
	}

	@Test
	void enforcesColumnLengthAndRejectsNonbinaryConfiguration() throws Exception {
		Files.write(binary, new byte[9]);
		final Path input = file("csv", "image.bin");
		final var report = jdbc.importFile(input).into(Item.class).binaryFiles(directory, "payload")
				.validate(ImportOperation.INSERT);
		assertEquals(ImportError.Code.OUT_OF_RANGE, report.getErrors().getFirst().code());
		assertThrows(IllegalArgumentException.class, () -> jdbc.importFile(input).into(Item.class)
				.binaryFiles(directory, "note").insert());
	}

	@Test
	void rejectsEscapingPathsUnlessExplicitlyAllowed() throws Exception {
		final Path base = Files.createDirectory(directory.resolve("files"));
		final Path input = file("csv", "../image.bin");
		final var importer = jdbc.importFile(input).into(Item.class).binaryFiles(base, "payload");
		assertFalse(importer.validate(ImportOperation.INSERT).isValid());
		importer.allowOutsideFileDirectory().insert();
		assertArrayEquals(Files.readAllBytes(binary), item().payload());
	}

	@Test
	void mapsHeadersAndPreservesNull() throws Exception {
		final Path input = Files.writeString(directory.resolve("mapped.csv"), "id,Image\n1,\n");
		jdbc.importFile(input).into(Item.class).mapColumn("Image", "payload")
				.binaryFiles(directory, "payload").insert();
		assertNull(item().payload());
	}

	private ImportValueValidator changeAfterValidation() {
		return context -> new ImportValueValidator.Session() {
			public boolean appliesTo(final String name) { return false; }
			public void validate(final String name, final Object value, final Consumer<String> violations) { }
			public void close() {
				try {
					Files.write(binary, new byte[] { 9, 8, 7 }); // same size, different content
				} catch (final java.io.IOException e) {
					throw new java.io.UncheckedIOException(e);
				}
			}
		};
	}

	@ParameterizedTest
	@ValueSource(strings = { "csv", "jsonl", "yaml" })
	void rollsBackWhenReferencedBytesChangeAfterValidation(final String format) throws Exception {
		final var input = jdbc.importFile(file(format, "image.bin")).into(Item.class)
				.binaryFiles(directory, "payload").valueValidator(changeAfterValidation());
		final ImportException failure = assertThrows(ImportException.class, input::insert);
		assertEquals(ImportException.Reason.FILE_CHANGED, failure.getReason());
		assertEquals(0, count());
	}

	@Test
	void fingerprintsMvelResultsToo() throws Exception {
		final var input = jdbc.importFile(file("csv", "${readFileAsBytes('image.bin')}")).into(Item.class)
				.expressions(directory).valueValidator(changeAfterValidation());
		assertEquals(ImportException.Reason.FILE_CHANGED,
				assertThrows(ImportException.class, input::insert).getReason());
		assertEquals(0, count());
	}

	@Test
	void readsExcelAndParquetFilePaths() throws Exception {
		final Path excel = directory.resolve("input.xlsx");
		try (var book = new org.apache.poi.xssf.usermodel.XSSFWorkbook()) {
			final var sheet = book.createSheet();
			final var header = sheet.createRow(0);
			header.createCell(0).setCellValue("id");
			header.createCell(1).setCellValue("payload");
			final var row = sheet.createRow(1);
			row.createCell(0).setCellValue(1);
			row.createCell(1).setCellValue("image.bin");
			try (var output = Files.newOutputStream(excel)) {
				book.write(output);
			}
		}
		final var table = new Table("input");
		table.getColumns().add(new Column("id").setDataType(DataType.INT));
		table.getColumns().add(new Column("payload").setDataType(DataType.VARCHAR));
		table.getRows().add(row -> {
			row.put("id", 1);
			row.put("payload", "image.bin");
		});
		final Path parquet = directory.resolve("input.parquet");
		ParquetTableIO.write(parquet, table);
		for (final Path path : new Path[] { excel, parquet }) {
			jdbc.sql("DELETE FROM \"binary_item\"").update();
			jdbc.importFile(path).into(Item.class).binaryFiles(directory, "payload").insert();
			assertArrayEquals(Files.readAllBytes(binary), item().payload());
		}
	}

	@Test
	void rejectsBadExpressionsAndOversizedResultsAndRestoresBasePath() throws Exception {
		for (final String expression : new String[] { "${1 +}", "${new File('missing.bin')}",
				"${readFileAsBytes('image.bin')}", "${new java.util.ArrayList()}" }) {
			MvelUtils.setBasePath("previous");
			try {
				final var report = jdbc.importFile(file("csv", expression)).into(Item.class)
						.expressions(directory).maxFileBytes(2).validate(ImportOperation.INSERT);
				assertFalse(report.isValid(), expression);
				assertEquals(expression, report.getErrors().getFirst().value());
				assertFalse(report.getErrors().getFirst().toString().contains(expression));
				assertEquals("previous", MvelUtils.getBasePath());
			} finally {
				MvelUtils.setBasePath(null);
			}
		}
		assertEquals(0, count());
	}

	@Test
	void doesNotReevaluateReturnedTextAndStrictlyChecksNumericResults() throws Exception {
		final Path text = Files.writeString(directory.resolve("text.csv"), "id,note\n1,${literal}\n");
		jdbc.importFile(text).into(Item.class).expressions(directory)
				.expressionVariables(Map.of("literal", "${1 / 0}")).insert();
		assertEquals("${1 / 0}", item().note());
		final Path overflow = Files.writeString(directory.resolve("overflow.csv"), "id\n${2147483648L}\n");
		final var report = jdbc.importFile(overflow).into(Item.class).expressions(directory)
				.validate(ImportOperation.INSERT);
		assertEquals(ImportError.Code.OUT_OF_RANGE, report.getErrors().getFirst().code());
	}

	@Test
	void multipleFilesAndJoinedTransactionRetainExistingGuarantees() throws Exception {
		final Path first = file("csv", "image.bin");
		final Path second = Files.writeString(directory.resolve("second.csv"), "id,payload\n2,image.bin\n");
		assertThrows(IllegalStateException.class, () -> jdbc.inTransaction(tx -> {
			tx.importFiles(first, second).into(Item.class).binaryFiles(directory, "payload").insert();
			assertEquals(2, tx.sql("SELECT COUNT(*) FROM \"binary_item\"").query(Long.class).single());
			throw new IllegalStateException("Rollback caller transaction");
		}));
		assertEquals(0, count());
		jdbc.importFiles(first, second).into(Item.class).binaryFiles(directory, "payload").insert();
		assertEquals(2, count());
	}

	@Test
	void preservesBase64AndBlankLinesWhenExpressionsAreEnabled() throws Exception {
		final Path input = Files.writeString(directory.resolve("base64.csv"), "id,payload\n\n1,AP8=\n");
		jdbc.importFile(input).into(Item.class).expressions(directory).insert();
		assertArrayEquals(new byte[] { 0, (byte) 255 }, item().payload());
	}

	@Test
	void rejectsUnusedFileOptions() throws Exception {
		final Path input = file("csv", "image.bin");
		assertThrows(IllegalArgumentException.class, () -> jdbc.importFile(input).into(Item.class)
				.expressionVariables(Map.of("name", "image.bin")).insert());
		assertThrows(IllegalArgumentException.class, () -> jdbc.importFile(input).into(Item.class)
				.maxFileBytes(1).insert());
		assertThrows(IllegalArgumentException.class, () -> jdbc.importFile(input).into(Item.class)
				.expressions(directory).allowOutsideFileDirectory().insert());
	}

	@Test
	void importsBlobColumnsThroughExistingJdbcRoutes() throws Exception {
		database.execute("ALTER TABLE \"binary_item\" ALTER COLUMN \"content\" BLOB");
		jdbc.binding(Item.class).table().getColumns().get("content").setDataType(DataType.BLOB);
		final var input = jdbc.importFile(file("csv", "image.bin")).into(Item.class)
				.binaryFiles(directory, "payload");
		input.insert();
		assertArrayEquals(Files.readAllBytes(binary), item().payload());
		Files.write(binary, new byte[] { 3, 4 });
		input.merge();
		assertArrayEquals(new byte[] { 3, 4 }, item().payload());
	}
}

class FileBinaryImportHsqlTest extends FileBinaryImportTest {
	@Override
	TestDatabase open() throws Exception {
		return TestDatabase.hsql();
	}
}
