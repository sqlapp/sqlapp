/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hirdb;

import static org.junit.jupiter.api.Assertions.*;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import javax.sql.DataSource;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.command.generator.GenerateDataInsertCommand;
import dev.sqlapp.data.db.command.generator.config.ColumnGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;

/** Dedicated-object checks for the local V10 evaluation server; never ordinary test/check. */
@Tag("hirdb-ordinary")
class HiRDBValuesIntegrationTest {
	private record Temporal(String type, DataType dataType, Integer precision, Object value) {
		Column column() {
			return new Column("C").setDataType(dataType).setLength(precision == null ? null : precision.longValue());
		}
	}

	@Test
	void generatedTemporalConstantsRoundTripInValuesWhereAndDefaults() throws Exception {
		var date = LocalDate.of(2026, 1, 2);
		var time = LocalTime.of(3, 4, 5);
		var timestamp = LocalDateTime.of(date, time);
		var cases = List.of(new Temporal("DATE", DataType.DATE, null, date),
				new Temporal("TIME", DataType.TIME, null, time),
				new Temporal("TIMESTAMP(0)", DataType.TIMESTAMP, 0, timestamp),
				new Temporal("TIMESTAMP(6)", DataType.TIMESTAMP, 6, timestamp),
				new Temporal("TIMESTAMP(2)", DataType.TIMESTAMP, 2, timestamp.withNano(120000000)),
				new Temporal("TIMESTAMP(4)", DataType.TIMESTAMP, 4, timestamp.withNano(123400000)),
				new Temporal("TIMESTAMP(6)", DataType.TIMESTAMP, 6, timestamp.withNano(123000000)),
				new Temporal("TIMESTAMP(6)", DataType.TIMESTAMP, 6, timestamp.withNano(123456000)));
		for (var test : cases) {
			try (var f = new Fixture()) {
				String literal = DialectHolder.defaultDialect.getSqlValueDefinition(test.column(), test.value());
				f.table("V1_TEMP", "ID INTEGER, C " + test.type() + " DEFAULT " + literal);
				f.execute("INSERT INTO " + f.name("V1_TEMP") + " VALUES (1, " + literal + ")");
				f.execute("INSERT INTO " + f.name("V1_TEMP") + " (ID) VALUES (2)");
				try (var s = f.connection.createStatement(); var rows = s.executeQuery(
						"SELECT C FROM " + f.name("V1_TEMP") + " WHERE C=" + literal + " ORDER BY ID")) {
					for (int i = 0; i < 2; i++) {
						assertTrue(rows.next(), test.type() + " " + literal);
						Object actual = switch (test.dataType()) {
						case DATE -> rows.getDate(1).toLocalDate();
						case TIME -> rows.getTime(1).toLocalTime();
						default -> rows.getTimestamp(1).toLocalDateTime();
						};
						assertEquals(test.value(), actual, test.type() + " " + literal);
					}
					assertFalse(rows.next());
				}
				System.out.println("Temporal VALUES/WHERE/DEFAULT verified: " + test.type() + " " + literal);
			}
		}
	}

	@Test
	void originalFunctionDefaultsAreRejectedAndFinerTimestampIsTruncated() throws Exception {
		try (var f = new Fixture()) {
			f.table("V1_RAW", "C TIMESTAMP(2)");
			f.execute("INSERT INTO " + f.name("V1_RAW") + " VALUES (TIMESTAMP('2026-01-02 03:04:05.123456'))");
			assertEquals(0, f.scalar("SELECT COUNT(*) FROM " + f.name("V1_RAW")
					+ " WHERE C=TIMESTAMP('2026-01-02 03:04:05.123456')"));
			try (var s = f.connection.createStatement(); var rows = s.executeQuery("SELECT C FROM " + f.name("V1_RAW"))) {
				assertTrue(rows.next());
				assertEquals(LocalDateTime.parse("2026-01-02T03:04:05.12"), rows.getTimestamp(1).toLocalDateTime());
			}
			for (String definition : List.of("DATE DEFAULT DATE('2026-01-02')", "TIME DEFAULT TIME('03:04:05')",
					"TIMESTAMP(6) DEFAULT TIMESTAMP('2026-01-02 03:04:05.123456')")) {
				f.requireAbsent("TABLE", "V1_BADDEF");
				SQLException failure = assertThrows(SQLException.class,
						() -> f.table("V1_BADDEF", "C " + definition));
				assertError(failure, -105, "42602");
			}
		}
	}

	@Test
	void serverRejectsFractionalTimeAndNanosecondTimestampFunctions() throws Exception {
		try (var f = new Fixture()) {
			f.table("V1_TIME", "C TIME");
			assertError(assertThrows(SQLException.class, () -> f.execute("INSERT INTO " + f.name("V1_TIME")
					+ " VALUES (TIME('03:04:05.123456'))")), -425, "42782");
			f.table("V1_STAMP", "C TIMESTAMP(6)");
			assertError(assertThrows(SQLException.class, () -> f.execute("INSERT INTO " + f.name("V1_STAMP")
					+ " VALUES (TIMESTAMP('2026-01-02 03:04:05.123456789'))")), -425, "42782");
		}
	}

	@Test
	void type4DriverRefusesReturningGeneratedKeys() throws Exception {
		try (var f = new Fixture()) {
			f.table("V1_KEYS", "ID INTEGER");
			assertFalse(f.connection.getMetaData().supportsGetGeneratedKeys());
			assertError(assertThrows(SQLException.class, () -> {
				try (var p = f.connection.prepareStatement("INSERT INTO " + f.name("V1_KEYS") + " VALUES (1)",
						Statement.RETURN_GENERATED_KEYS)) {
					p.executeUpdate();
					try (var rows = p.getGeneratedKeys()) {
						assertTrue(rows.next());
					}
				}
			}), -1020009, "R2400");
			assertEquals(0, f.scalar("SELECT COUNT(*) FROM " + f.name("V1_KEYS")));
		}
	}

	@Test
	void ordinaryGenerationUsesTheDriverDefaultHoldability() throws Exception {
		try (var f = new Fixture()) {
			f.table("V1_PLAIN", "NAME VARCHAR(20)");
			generator(f, "V1_PLAIN", "INSERT INTO " + f.name("V1_PLAIN") + " (NAME) VALUES (/*NAME*/'x');", 500).run();
			assertEquals(5, f.scalar("SELECT COUNT(DISTINCT NAME) FROM " + f.name("V1_PLAIN")));
		}
	}

	@Test
	void statementAndResultSetFetchSizesAccept4096AndReject4097() throws Exception {
		try (var f = new Fixture()) {
			f.table("V2_FETCH", "ID INTEGER");
			f.execute("INSERT INTO " + f.name("V2_FETCH") + " VALUES (1)");
			String sql = "SELECT ID FROM " + f.name("V2_FETCH");
			for (int size : new int[] { 0, 1, 4095, 4096, 4097, 10000 }) {
				try (var statement = f.connection.createStatement()) {
					if (size > 4096) {
						assertError(assertThrows(SQLException.class, () -> statement.setFetchSize(size)), -1020012, "R2400");
					} else {
						statement.setFetchSize(size);
						assertEquals(size, statement.getFetchSize());
						try (var rows = statement.executeQuery(sql)) { assertTrue(rows.next()); }
					}
				}
				try (var statement = f.connection.prepareStatement(sql)) {
					if (size > 4096) {
						assertError(assertThrows(SQLException.class, () -> statement.setFetchSize(size)), -1020012, "R2400");
					} else {
						statement.setFetchSize(size);
						assertEquals(size, statement.getFetchSize());
						try (var rows = statement.executeQuery()) { assertTrue(rows.next()); }
					}
				}
				try (var statement = f.connection.createStatement(); var rows = statement.executeQuery(sql)) {
					if (size > 4096) {
						assertError(assertThrows(SQLException.class, () -> rows.setFetchSize(size)), -1020012, "R2400");
					} else {
						rows.setFetchSize(size);
						assertEquals(size, rows.getFetchSize());
						assertTrue(rows.next());
					}
				}
			}
		}
	}

	@Test
	void currentSchemaMatchesUnqualifiedTablesEvenWithLowercaseLogin() throws Exception {
		try (var f = new Fixture()) {
			f.table("V2_SCHEMA", "ID INTEGER");
			f.execute("INSERT INTO " + f.name("V2_SCHEMA") + " VALUES (42)");
			var logins = new java.util.LinkedHashSet<>(List.of(required("HIRDB_USER"),
					required("HIRDB_USER").toUpperCase(java.util.Locale.ROOT),
					required("HIRDB_USER").toLowerCase(java.util.Locale.ROOT)));
			for (String login : logins) {
				try (var connection = DriverManager.getConnection(required("HIRDB_JDBC_URL"), login, required("HIRDB_PASSWORD"))) {
					assertThrows(AbstractMethodError.class, connection::getSchema);
					String current = DialectHolder.defaultDialect.getCatalogReader().getSchemaReader().getCurrentSchemaName(connection);
					assertTrue(f.schema.equals(current), "Server current schema must match the authorized schema, including case");
					try (var s = connection.createStatement(); var rows = s.executeQuery("SELECT ID FROM SQLAPP_HIRDB_V2_SCHEMA")) {
						assertTrue(rows.next());
						assertEquals(42, rows.getInt(1));
					}
					if (!login.equals(current))
						assertFalse(connection.getMetaData().getUserName().equals(current), "Client metadata retains login case");
				}
			}
		}
	}

	@Test
	void exportWorksWithDefaultFetchSizeAndOnlyCurrentSchema(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
		try (var f = new Fixture()) {
			f.table("V2_EXPORT", "ID INTEGER, NAME VARCHAR(20)");
			for (int i = 1; i <= 5; i++)
				f.execute("INSERT INTO " + f.name("V2_EXPORT") + " VALUES (" + i + ", 'export" + i + "')");
			var command = new dev.sqlapp.data.db.command.export.ExportDataCommand();
			command.setDataSource(new EvaluationDataSource());
			command.setCloseDataSource(false);
			command.setOnlyCurrentSchema(true);
			command.setIncludeTables("SQLAPP_HIRDB_V2_EXPORT");
			command.setOutputDirectory(directory.toFile());
			command.setOutputFileType(dev.sqlapp.data.schemas.rowiterator.DataFormat.CSV);
			command.setOut(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
			command.setErr(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
			command.run();
			try (var files = java.nio.file.Files.walk(directory)) {
				var csv = files.filter(p -> p.getFileName().toString().endsWith(".csv")).toList();
				assertEquals(1, csv.size());
				var lines = java.nio.file.Files.readAllLines(csv.getFirst(), java.nio.charset.StandardCharsets.UTF_8);
				assertEquals(6, lines.size());
				for (int i = 1; i <= 5; i++) {
					String expected = "export" + i;
					assertEquals(1, lines.stream().filter(line -> line.contains(expected)).count());
				}
			}
		}
	}

	@Test
	void queryLookupsUseTheirDefaultFetchSize() throws Exception {
		try (var f = new Fixture()) {
			f.table("V2_LOOKUP", "ID INTEGER, NAME VARCHAR(20)");
			f.execute("INSERT INTO " + f.name("V2_LOOKUP") + " VALUES (1, 'lookup')");
			var query = new dev.sqlapp.data.db.command.generator.config.QueryGeneratorConfig();
			query.setTableGeneratorConfig(new TableGeneratorConfig());
			query.setSelectSql("SELECT NAME FROM " + f.name("V2_LOOKUP"));
			query.loadData(f.connection); // Shared by INSERT, file and tree-JSONL generators.
			assertEquals(1, query.getValues().size());
		}
	}

	@Test
	void snapshotStreamsApplyEachConnectionsFetchLimit() throws Exception {
		try (var f = new Fixture()) {
			f.table("V2_SNAP_SRC", "ID INTEGER, NAME VARCHAR(20)");
			f.table("V2_SNAP_DST", "ID INTEGER, NAME VARCHAR(20), VALID_FROM TIMESTAMP(6), VALID_TO TIMESTAMP(6)");
			f.execute("INSERT INTO " + f.name("V2_SNAP_SRC") + " VALUES (1, 'snapshot')");
			var source = new dev.sqlapp.data.schemas.Table("SQLAPP_HIRDB_V2_SNAP_SRC").setSchemaName(f.schema);
			source.getColumns().add(new Column("ID").setDataType(DataType.INT));
			source.getColumns().add(new Column("NAME").setDataType(DataType.VARCHAR).setLength(20));
			var target = source.clone().setName("SQLAPP_HIRDB_V2_SNAP_DST");
			target.getColumns().add(new Column("VALID_FROM").setDataType(DataType.TIMESTAMP).setLength(6));
			target.getColumns().add(new Column("VALID_TO").setDataType(DataType.TIMESTAMP).setLength(6));
			var definition = new dev.sqlapp.data.schemas.migration.MigrationSnapshotDefinition("hirdb-defaults",
					target.getName(), List.of("ID"), List.of("NAME"), "VALID_FROM", "VALID_TO", null, true);
			var defaults = new dev.sqlapp.data.db.command.migration.snapshot.MigrationSnapshotConfiguration();
			try (var read = connect(); var write = connect()) {
				var result = dev.sqlapp.jdbc.snapshot.JdbcStreamingMigrationSnapshotExecutor.execute(read, write,
						source, target, definition, java.time.Instant.parse("2026-01-02T03:04:05Z"),
						defaults.getFetchSize(), defaults.getBatchSize());
				write.commit();
				assertEquals(1, result.insertedRows());
			}
			assertEquals(1, f.scalar("SELECT COUNT(*) FROM " + f.name("V2_SNAP_DST") + " WHERE NAME='snapshot'"));
		}
	}

	@Test
	void generatedKeyDirectiveFailsClearlyBeforeInsertingRows() throws Exception {
		try (var f = new Fixture()) {
			f.table("V1_ORDERS", "ID INTEGER, NAME VARCHAR(20)");
			f.table("V1_LINES", "ORDER_ID INTEGER, NAME VARCHAR(20)");
			var command = generator(f, "V1_ORDERS", "/*%statement generatedKeys=true*/\nINSERT INTO "
					+ f.name("V1_ORDERS") + " (NAME) VALUES (/*NAME*/'x');\nINSERT INTO " + f.name("V1_LINES")
					+ " (ORDER_ID, NAME) VALUES (/*ID*/0, /*NAME*/'x');", 1);
			var error = assertThrows(RuntimeException.class, command::run);
			assertTrue(error.toString().contains("returns no generated keys"), error.toString());
			assertEquals(0, f.scalar("SELECT COUNT(*) FROM " + f.name("V1_ORDERS")));
			assertEquals(0, f.scalar("SELECT COUNT(*) FROM " + f.name("V1_LINES")));
		}
	}

	@org.junit.jupiter.params.ParameterizedTest
	@org.junit.jupiter.params.provider.EnumSource(value = dev.sqlapp.data.schemas.rowiterator.DataFormat.class,
			names = { "CSV", "TSV", "JSONL" })
	void fileGenerationRoundTripsEveryFormatWithLiveLookups(
			dev.sqlapp.data.schemas.rowiterator.DataFormat format,
			@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
		try (var f = new Fixture()) {
			createOutputTables(f);
			var command = new dev.sqlapp.data.db.command.generator.GenerateDataFileCommand();
			command.setDataSource(new EvaluationDataSource());
			command.setCloseDataSource(false);
			command.setOnlyCurrentSchema(true);
			command.setIncludeTables(outputTableNames());
			command.setOutputDirectory(directory.toFile());
			command.setOutputFileType(format);
			command.setTableConfigs(outputConfigs(f, false));
			mute(command);
			assertEquals(10000, command.getFetchSize());
			command.run();
			assertTrue(command.getNotes().isEmpty(), "Live lookups must not be skipped");
			assertEquals(Map.of(outputTableNames()[0], 5L, outputTableNames()[1], 10L, outputTableNames()[2], 10L),
					command.getGeneratedCountsByTable());
			assertEquals(3, command.getWrittenFiles().size());
			var parent = readGeneratedRows(directory.resolve(outputTableNames()[0] + "." + format.getFileExtension()), format);
			var child = readGeneratedRows(directory.resolve(outputTableNames()[1] + "." + format.getFileExtension()), format);
			var leaf = readGeneratedRows(directory.resolve(outputTableNames()[2] + "." + format.getFileExtension()), format);
			verifyGeneratedRows(parent, 1001, 5);
			verifyGeneratedRows(child, 2001, 10);
			verifyGeneratedRows(leaf, 3001, 10);
			for (var row : parent)
				assertEquals(2, child.stream().filter(c -> number(c.get("PARENT_ID")) == number(row.get("ID"))).count());
			for (var row : child)
				assertEquals(1, leaf.stream().filter(c -> number(c.get("CHILD_ID")) == number(row.get("ID"))).count());
			assertEquals(3, f.scalar("SELECT COUNT(*) FROM " + f.name("V3_LOOKUP")));
			assertOutputTablesEmpty(f);
			System.out.println("Verified complete " + format + " generation: 5/10/10 rows, lookup text and both foreign keys");
		}
	}

	@org.junit.jupiter.params.ParameterizedTest
	@org.junit.jupiter.params.provider.ValueSource(booleans = { false, true })
	void treeJsonlGenerationRoundTripsThreeLevelsWithLiveLookups(boolean includeForeignKeys,
			@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
		try (var f = new Fixture()) {
			createOutputTables(f);
			var command = new dev.sqlapp.data.db.command.generator.GenerateDataTreeJsonlCommand();
			command.setDataSource(new EvaluationDataSource());
			command.setCloseDataSource(false);
			command.setOnlyCurrentSchema(true);
			command.setIncludeTables(outputTableNames());
			var output = directory.resolve("three-level.jsonl");
			command.setOutputFile(output.toFile());
			command.setTableConfigs(outputConfigs(f, true));
			if (includeForeignKeys) command.setOmitTreeForeignKeys(false);
			mute(command);
			assertEquals(10000, command.getFetchSize());
			command.run();
			assertTrue(command.getNotes().isEmpty(), "Live lookups must not be skipped");
			assertEquals(5, command.getGeneratedRootCount());
			assertEquals(Map.of(outputTableNames()[0], 5L, outputTableNames()[1], 10L, outputTableNames()[2], 10L),
					command.getGeneratedCountsByTable());
			var roots = readGeneratedRows(output, dev.sqlapp.data.schemas.rowiterator.DataFormat.JSONL);
			var children = new ArrayList<Map<String, Object>>();
			var leaves = new ArrayList<Map<String, Object>>();
			verifyGeneratedRows(roots, 1001, 5);
			for (var parent : roots) {
				var nestedChildren = nestedRows(parent.get(outputTableNames()[1]));
				assertEquals(2, nestedChildren.size());
				for (var child : nestedChildren) {
					if (includeForeignKeys) assertEquals(number(parent.get("ID")), number(child.get("PARENT_ID")));
					else assertFalse(child.containsKey("PARENT_ID"));
					var nestedLeaves = nestedRows(child.get(outputTableNames()[2]));
					assertEquals(1, nestedLeaves.size());
					for (var leaf : nestedLeaves) {
						if (includeForeignKeys) assertEquals(number(child.get("ID")), number(leaf.get("CHILD_ID")));
						else assertFalse(leaf.containsKey("CHILD_ID"));
						leaves.add(leaf);
					}
					children.add(child);
				}
			}
			verifyGeneratedRows(children, 2001, 10);
			verifyGeneratedRows(leaves, 3001, 10);
			assertOutputTablesEmpty(f);
			try (var files = java.nio.file.Files.list(directory)) {
				assertEquals(1, files.count(), "Atomic output must leave only the final JSONL file");
			}
			System.out.println("Verified complete tree JSONL generation: 5 roots / 10 children / 10 leaves; explicit FK=" + includeForeignKeys);
		}
	}

	private static final List<String> OUTPUT_LABELS = List.of("東京,one", "quote\"two", "tab\tline\n三");

	private static String[] outputTableNames() {
		return new String[] { "SQLAPP_HIRDB_V3_PARENT", "SQLAPP_HIRDB_V3_CHILD", "SQLAPP_HIRDB_V3_LEAF" };
	}

	private void createOutputTables(Fixture f) throws Exception {
		f.table("V3_LOOKUP", "CODE INTEGER, LABEL VARCHAR(80)");
		try (var p = f.connection.prepareStatement("INSERT INTO " + f.name("V3_LOOKUP") + " VALUES (?, ?)")) {
			for (int i = 0; i < OUTPUT_LABELS.size(); i++) {
				p.setInt(1, i); p.setString(2, OUTPUT_LABELS.get(i)); p.executeUpdate();
			}
		}
		var schema = new dev.sqlapp.data.schemas.Schema(f.schema);
		var tables = new ArrayList<dev.sqlapp.data.schemas.Table>();
		for (String name : outputTableNames()) {
			var table = new dev.sqlapp.data.schemas.Table(name);
			schema.getTables().add(table);
			table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
			if (!tables.isEmpty()) {
				String fkColumn = tables.size() == 1 ? "PARENT_ID" : "CHILD_ID";
				table.getColumns().add(new Column(fkColumn).setDataType(DataType.INT).setNotNull(true));
				var key = new dev.sqlapp.data.schemas.ForeignKeyConstraint("SQLAPP_HIRDB_V3_FK" + tables.size());
				key.getColumns().add(table.getColumns().get(fkColumn));
				key.setRelatedColumns(tables.getLast().getColumns().get("ID"));
				table.getConstraints().add(key);
			}
			table.getColumns().add(new Column("LABEL").setDataType(DataType.VARCHAR).setLength(80));
			table.setPrimaryKey(table.getColumns().get("ID"));
			tables.add(table);
		}
		for (var table : tables) f.tableModel(table);
	}

	private Map<String, List<TableGeneratorConfig>> outputConfigs(Fixture f, boolean tree) {
		var configs = new java.util.LinkedHashMap<String, List<TableGeneratorConfig>>();
		for (int i = 0; i < outputTableNames().length; i++) {
			var config = new TableGeneratorConfig();
			config.setName(outputTableNames()[i]);
			int rows = i == 0 ? 5 : tree ? (i == 1 ? 2 : 1) : 10;
			config.setDataSourceExpression("iterator(" + rows + ")");
			var id = new ColumnGeneratorConfig();
			id.setName("ID"); id.setNextValue(((i + 1) * 1000 + 1) + " + _index");
			config.addColumn(id);
			if (i != 0) {
				String fkName = i == 1 ? "PARENT_ID" : "CHILD_ID";
				var fk = new ColumnGeneratorConfig();
				fk.setName(fkName);
				if (!tree) {
					String group = "SQLAPP_HIRDB_V3_FK" + i;
					var query = new dev.sqlapp.data.db.command.generator.config.QueryGeneratorConfig();
					query.setGenerationGroup(group);
					query.setSelectSql("SELECT ID FROM " + f.name(i == 1 ? "V3_PARENT" : "V3_CHILD"));
					query.setColumnMappingExpression("['" + fkName + "': ID]");
					config.addQueryDefinition(query);
					fk.setLookupGroup(group);
				}
				config.addColumn(fk);
			}
			var lookup = new dev.sqlapp.data.db.command.generator.config.QueryGeneratorConfig();
			lookup.setGenerationGroup("externalLabels");
			lookup.setSelectSql("SELECT LABEL FROM " + f.name("V3_LOOKUP") + " ORDER BY CODE");
			lookup.setColumnMappingExpression("['LABEL': LABEL]");
			config.addQueryDefinition(lookup);
			var label = new ColumnGeneratorConfig();
			label.setName("LABEL"); label.setLookupGroup("externalLabels");
			config.addColumn(label);
			configs.put(config.getName(), List.of(config));
		}
		return configs;
	}

	private static void mute(dev.sqlapp.data.db.command.AbstractCommand command) {
		command.setOut(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
		command.setErr(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
	}

	@SuppressWarnings("unchecked")
	private List<Map<String, Object>> readGeneratedRows(java.nio.file.Path file,
			dev.sqlapp.data.schemas.rowiterator.DataFormat format) throws Exception {
		var rows = new ArrayList<Map<String, Object>>();
		if (format == dev.sqlapp.data.schemas.rowiterator.DataFormat.JSONL) {
			var converter = dev.sqlapp.data.schemas.rowiterator.DataFormat.JSON.createJsonConverter();
			for (String line : java.nio.file.Files.readAllLines(file, java.nio.charset.StandardCharsets.UTF_8))
				rows.add(converter.fromJsonString(line, Map.class));
		} else {
			try (var reader = format.createCsvListReader(file.toFile(), "UTF-8")) {
				String[] headers = reader.read();
				assertNotNull(headers);
				String[] values;
				while ((values = reader.read()) != null) {
					assertEquals(headers.length, values.length);
					var row = new java.util.LinkedHashMap<String, Object>();
					for (int i = 0; i < headers.length; i++) row.put(headers[i], values[i]);
					rows.add(row);
				}
			}
		}
		return rows;
	}

	@SuppressWarnings("unchecked")
	private List<Map<String, Object>> nestedRows(Object value) {
		assertInstanceOf(List.class, value);
		return (List<Map<String, Object>>) value;
	}

	private int number(Object value) {
		return value instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(value));
	}

	private void verifyGeneratedRows(List<Map<String, Object>> rows, int firstId, int count) {
		assertEquals(count, rows.size());
		for (int i = 0; i < count; i++) {
			assertEquals(firstId + i, number(rows.get(i).get("ID")));
			assertEquals(OUTPUT_LABELS.get(i % OUTPUT_LABELS.size()), rows.get(i).get("LABEL"));
		}
	}

	private void assertOutputTablesEmpty(Fixture f) throws SQLException {
		for (String suffix : List.of("V3_PARENT", "V3_CHILD", "V3_LEAF"))
			assertEquals(0, f.scalar("SELECT COUNT(*) FROM " + f.name(suffix)), "File generation must not insert into its modeled tables");
	}

	@Test
	void sequenceParentsAreResolvedByUniqueNameForEachChild() throws Exception {
		try (var f = new Fixture()) {
			f.sequence("V1_SEQ");
			f.table("V1_PARENT", "ID INTEGER NOT NULL PRIMARY KEY, NAME VARCHAR(20) NOT NULL, UNIQUE CLUSTER KEY (NAME)");
			f.table("V1_CHILD", "ORDER_ID INTEGER NOT NULL, NAME VARCHAR(20) NOT NULL");
			// The first key is deliberately different from a generator row number.
			f.execute("INSERT INTO " + f.name("V1_PARENT") + " VALUES (NEXT VALUE FOR " + f.name("V1_SEQ") + ", 'seed')");
			for (String expression : List.of("CURRENT VALUE FOR " + f.name("V1_SEQ"),
					"PREVIOUS VALUE FOR " + f.name("V1_SEQ")))
				assertError(assertThrows(SQLException.class, () -> f.execute("INSERT INTO " + f.name("V1_CHILD")
						+ " VALUES (" + expression + ", 'unused')")), -105, "42602");
			var currentValue = assertThrows(SQLException.class, () -> f.execute("INSERT INTO " + f.name("V1_CHILD")
					+ " VALUES (" + f.name("V1_SEQ") + ".CURRVAL, 'unused')"));
			assertError(currentValue, -251, "42740");
			String insert = "INSERT INTO " + f.name("V1_PARENT") + " (ID, NAME) VALUES (NEXT VALUE FOR "
					+ f.name("V1_SEQ") + ", /*NAME*/'x');\nINSERT INTO " + f.name("V1_CHILD")
					+ " (ORDER_ID, NAME) SELECT ID, NAME FROM " + f.name("V1_PARENT") + " WHERE NAME=/*NAME*/'x';";
			generator(f, "V1_PARENT", insert, 1).run();
			assertEquals(6, f.scalar("SELECT COUNT(*) FROM " + f.name("V1_PARENT")));
			assertEquals(5, f.scalar("SELECT COUNT(*) FROM " + f.name("V1_CHILD")));
			assertEquals(5, f.scalar("SELECT COUNT(*) FROM " + f.name("V1_PARENT") + " P INNER JOIN "
					+ f.name("V1_CHILD") + " C ON C.ORDER_ID=P.ID AND C.NAME=P.NAME"));
			assertEquals(5, f.scalar("SELECT COUNT(DISTINCT ORDER_ID) FROM " + f.name("V1_CHILD")));
			assertEquals(101, f.scalar("SELECT MIN(ORDER_ID) FROM " + f.name("V1_CHILD")));
		}
	}

	@Test
	void inListAndParameterBoundariesAre30000() throws Exception {
		try (var f = new Fixture()) {
			f.table("V1_IN", "ID INTEGER");
			f.execute("INSERT INTO " + f.name("V1_IN") + " VALUES (1)");
			for (int count : new int[] { 30000, 30001 }) {
				for (boolean bind : new boolean[] { false, true }) {
					String sql = "SELECT COUNT(*) FROM " + f.name("V1_IN") + " WHERE ID IN ("
							+ String.join(",", Collections.nCopies(count, bind ? "?" : "1")) + ")";
					if (count == 30000) {
						assertEquals(1, inCount(f.connection, sql, bind ? count : 0));
					} else {
						SQLException error = assertThrows(SQLException.class,
								() -> inCount(f.connection, sql, bind ? count : 0));
						assertError(error, bind ? -129 : -137, bind ? "425A0" : "427A2");
					}
				}
			}
			// Stay within the parameter limit to expose the IN-list limit itself.
			String mixed = "SELECT COUNT(*) FROM " + f.name("V1_IN") + " WHERE ID IN ("
					+ String.join(",", Collections.nCopies(30000, "?")) + ",1)";
			assertError(assertThrows(SQLException.class, () -> inCount(f.connection, mixed, 30000)), -137, "427A2");
		}
	}

	private static int inCount(Connection connection, String sql, int parameters) throws SQLException {
		try (var statement = connection.prepareStatement(sql)) {
			for (int i = 1; i <= parameters; i++)
				statement.setInt(i, 1);
			try (var rows = statement.executeQuery()) {
				assertTrue(rows.next());
				return rows.getInt(1);
			}
		}
	}

	private static void assertError(SQLException error, int code, String state) {
		assertEquals(code, error.getErrorCode());
		assertEquals(state, error.getSQLState());
		// Do not print driver messages: they can contain connection settings.
		System.out.println("Expected HiRDB rejection: code=" + code + ", SQLState=" + state);
	}

	private GenerateDataInsertCommand generator(Fixture f, String suffix, String sql, int batchSize) throws SQLException {
		String table = "SQLAPP_HIRDB_" + suffix;
		var config = new TableGeneratorConfig();
		config.setName(table);
		f.table("V1_SEED", "ID INTEGER");
		f.execute("INSERT INTO " + f.name("V1_SEED") + " VALUES (0)");
		config.setStartValueSql("SELECT ID FROM " + f.name("V1_SEED"));
		config.setDataSourceExpression("iterator(5)");
		config.setColumnMappingExpression("new java.util.HashMap()");
		config.setInsertSql(sql);
		var column = new ColumnGeneratorConfig();
		column.setName("NAME");
		column.setMinValue("'n0'");
		column.setNextValue("_previous.NAME + 'x'");
		config.addColumn(column);
		var command = new GenerateDataInsertCommand();
		command.setDataSource(new EvaluationDataSource());
		command.setCloseDataSource(false);
		// Keep schema and connection settings out of generated test logs.
		command.setOut(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
		command.setErr(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
		command.setOnlyCurrentSchema(true);
		command.setIncludeTables(table);
		command.setDmlBatchSize(batchSize);
		command.setTableConfigs(Map.of(table, List.of(config)));
		return command;
	}

	private static String required(String name) {
		String value = System.getenv(name);
		if (value == null || value.isBlank())
			throw new IllegalStateException("Set " + name + " for the authorized local HiRDB evaluation server");
		return value;
	}

	private static Connection connect() throws SQLException {
		return DriverManager.getConnection(required("HIRDB_JDBC_URL"), required("HIRDB_USER"), required("HIRDB_PASSWORD"));
	}

	private static final class EvaluationDataSource implements DataSource {
		@Override public Connection getConnection() throws SQLException { return connect(); }
		@Override public Connection getConnection(String user, String password) { throw new UnsupportedOperationException(); }
		@Override public PrintWriter getLogWriter() { return null; }
		@Override public void setLogWriter(PrintWriter writer) { throw new UnsupportedOperationException(); }
		@Override public int getLoginTimeout() { return 0; }
		@Override public void setLoginTimeout(int seconds) { throw new UnsupportedOperationException(); }
		@Override public Logger getParentLogger() { return Logger.getGlobal(); }
		@Override public <T> T unwrap(Class<T> type) throws SQLException { throw new SQLException("No wrapper"); }
		@Override public boolean isWrapperFor(Class<?> type) { return false; }
	}

	private static final class Fixture implements AutoCloseable {
		final String schema = required("HIRDB_SCHEMA");
		final Connection connection;
		final List<String[]> created = new ArrayList<>();

		Fixture() throws Exception {
			if (!"true".equals(System.getenv("HIRDB_ALLOW_DDL")))
				throw new IllegalStateException("Dedicated-object tests require HIRDB_ALLOW_DDL=true");
			Class.forName("JP.co.Hitachi.soft.HiRDB.JDBC.HiRDBDriver");
			connection = connect();
			connection.setAutoCommit(true);
		}

		String name(String suffix) {
			return "\"" + schema.replace("\"", "\"\"") + "\".\"SQLAPP_HIRDB_" + suffix + "\"";
		}

		void requireAbsent(String kind, String suffix) throws SQLException {
			assertEquals(0, catalogCount(kind, suffix), "Existing dedicated object must not be changed: " + suffix);
		}

		int catalogCount(String kind, String suffix) throws SQLException {
			String prefix = kind.equals("SEQUENCE") ? "SEQUENCE" : "TABLE";
			try (var p = connection.prepareStatement("SELECT COUNT(*) FROM MASTER.SQL_" + prefix + "S WHERE "
					+ prefix + "_SCHEMA=? AND " + prefix + "_NAME=?")) {
				p.setString(1, schema);
				p.setString(2, "SQLAPP_HIRDB_" + suffix);
				try (var rows = p.executeQuery()) {
					assertTrue(rows.next());
					return rows.getInt(1);
				}
			}
		}

		void table(String suffix, String columns) throws SQLException {
			requireAbsent("TABLE", suffix);
			execute("CREATE TABLE " + name(suffix) + " (" + columns + ")");
			created.add(new String[] { "TABLE", suffix });
		}

		void tableModel(dev.sqlapp.data.schemas.Table table) throws SQLException {
			String suffix = table.getName().substring("SQLAPP_HIRDB_".length());
			requireAbsent("TABLE", suffix);
			dev.sqlapp.data.db.sql.SqlFactory<dev.sqlapp.data.schemas.Table> factory = DialectHolder.defaultDialect
					.createSqlFactoryRegistry().getSqlFactory(table, dev.sqlapp.data.db.sql.SqlType.CREATE);
			factory.getOptions().setDecorateSchemaName(true);
			var operations = factory.createSql(table);
			assertFalse(operations.isEmpty());
			assertTrue(operations.getFirst().getSqlText().stripLeading().startsWith("CREATE TABLE"));
			boolean registered = false;
			for (var operation : operations) {
				execute(operation.getSqlText());
				if (!registered) {
					created.add(new String[] { "TABLE", suffix });
					registered = true;
				}
			}
		}

		void sequence(String suffix) throws SQLException {
			requireAbsent("SEQUENCE", suffix);
			execute("CREATE SEQUENCE " + name(suffix) + " START WITH 100 INCREMENT BY 1");
			created.add(new String[] { "SEQUENCE", suffix });
		}

		void execute(String sql) throws SQLException {
			try (var statement = connection.createStatement()) {
				statement.execute(sql);
			}
		}

		int scalar(String sql) throws SQLException {
			try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
				assertTrue(rows.next());
				return rows.getInt(1);
			}
		}

		@Override
		public void close() throws Exception {
			Throwable failure = null;
			try {
				for (int i = created.size() - 1; i >= 0; i--) {
					var object = created.get(i);
					try {
						execute("DROP " + object[0] + " " + name(object[1]));
						requireAbsent(object[0], object[1]);
						System.out.println("Cleanup verified: SQLAPP_HIRDB_" + object[1]);
					} catch (Throwable error) {
						if (failure == null) failure = error;
						else failure.addSuppressed(error);
					}
				}
			} finally {
				connection.close();
			}
			if (failure instanceof Exception exception) throw exception;
			if (failure instanceof Error error) throw error;
		}
	}
}
