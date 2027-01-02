/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.generator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.zaxxer.hikari.HikariDataSource;

import dev.sqlapp.data.db.command.generator.GeneratorLoadResult.Entry;
import dev.sqlapp.data.db.command.generator.GeneratorLoadResult.Status;
import dev.sqlapp.data.db.command.generator.config.ColumnGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.TableGeneratorConfig;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.db.datatype.DataType;

class GeneratorLoadResultTest extends AbstractGeneratorCommandTest {
	private HikariDataSource dataSource;

	@BeforeEach
	void createTables() throws Exception {
		// One connection: HSQLDB can deadlock when a pool connects during DDL of a schema.
		dataSource = new HikariDataSource();
		dataSource.setJdbcUrl("jdbc:hsqldb:mem:loads" + System.nanoTime());
		dataSource.setUsername("SA");
		dataSource.setMaximumPoolSize(1);
		executeSql(dataSource, "CREATE SCHEMA LOADS AUTHORIZATION DBA");
		executeSql(dataSource, "CREATE TABLE LOADS.T1 (ID INTEGER PRIMARY KEY)");
		executeSql(dataSource,
				"CREATE TABLE LOADS.T2 (ID INTEGER PRIMARY KEY CHECK (ID <> 15), FOREIGN KEY (ID) REFERENCES LOADS.T1)");
		executeSql(dataSource, "CREATE TABLE LOADS.T3 (ID INTEGER PRIMARY KEY REFERENCES LOADS.T2)");
	}

	@AfterEach
	void shutdown() throws Exception {
		executeSql(dataSource, "SHUTDOWN");
		dataSource.close();
	}

	private static TableGeneratorConfig config(final String table, final int rows) {
		final var config = new TableGeneratorConfig();
		config.setSchemaName("LOADS");
		config.setName(table);
		config.setStartValueSql("SELECT 0 AS SEED FROM (VALUES(0))");
		config.setDataSourceExpression("iterator(" + rows + ")");
		config.setColumnMappingExpression("new java.util.HashMap()");
		final var column = new ColumnGeneratorConfig();
		column.setName("ID");
		column.setMinValue("1");
		column.setNextValue("_previous.ID + 1");
		config.addColumn(column);
		return config;
	}

	private <T extends GenerateDataInsertCommand> T configure(final T command, final int second) {
		command.setDataSource(dataSource);
		command.setCloseDataSource(false);
		command.setIncludeSchemas("LOADS");
		command.setDmlBatchSize(4);
		command.setTableConfigs(Map.of("T3", List.of(config("T3", 5)), "T1", List.of(config("T1", 20)), "T2",
				List.of(config("T2", second))));
		return command;
	}

	private void assertRows(final Entry entry) throws Exception {
		try (var connection = dataSource.getConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT COUNT(*) FROM LOADS." + entry.tableName())) {
			assertTrue(rows.next());
			assertEquals(rows.getLong(1), entry.committedRows(), entry.toString());
		}
	}

	private static List<Status> states(final GeneratorLoadResult result) {
		return result.entries().stream().map(Entry::status).toList();
	}

	@Test
	void completedLoadStatesTheCommittedRows() throws Exception {
		final var command = configure(new GenerateDataInsertCommand(), 10);
		command.run();
		final var result = command.getLoadResult();
		assertEquals(List.of("T1", "T2", "T3"), result.entries().stream().map(Entry::tableName).toList());
		assertEquals(List.of(Status.COMPLETED, Status.COMPLETED, Status.COMPLETED), states(result));
		assertEquals(Arrays.asList(20L, 10L, 5L), result.entries().stream().map(Entry::plannedRows).toList());
		for (final var entry : result.entries())
			assertRows(entry);
	}

	@Test
	void failureInTheSecondTableWithoutCommitsInsideTables() throws Exception {
		final var command = configure(new GenerateDataInsertCommand(), 20);
		assertThrows(RuntimeException.class, command::run);
		final var result = command.getLoadResult();
		assertEquals(List.of(Status.COMPLETED, Status.FAILED, Status.NOT_STARTED), states(result));
		assertEquals(20L, result.entries().get(0).committedRows());
		assertEquals(0L, result.entries().get(1).committedRows());
		assertEquals(20L, result.entries().get(1).plannedRows());
		assertTrue(result.entries().get(1).error().contains("LOADS.T2"), result::toString);
		for (final var entry : result.entries().subList(0, 2))
			assertRows(entry);
		assertEquals(null, result.entries().get(2).committedRows());

		final File file = new File(testProjectDir, "result.json");
		result.write(file);
		assertTrue(Files.readString(file.toPath()).contains("\"NOT_STARTED\""));
	}

	@Test
	void failureInTheSecondTableWithCommitsInsideTables() throws Exception {
		for (final boolean count : new boolean[] { true, false }) {
			final var command = configure(new GenerateDataInsertCommand(), 20);
			command.setBatchesPerCommit(1);
			command.setCountRowsBeforeInsert(count);
			assertThrows(RuntimeException.class, command::run);
			final var failed = command.getLoadResult().entries().get(1);
			assertEquals(Status.FAILED, failed.status());
			// 15 is in the fourth batch of four rows.
			assertEquals(12L, failed.committedRows());
			assertEquals(count ? 20L : null, failed.plannedRows());
			assertRows(failed);
			executeSql(dataSource, "DELETE FROM LOADS.T2");
			executeSql(dataSource, "DELETE FROM LOADS.T1");
		}
	}

	@Test
	void failedCommitLeavesTheRowsUnknown() {
		final var command = configure(new GenerateDataInsertCommand() {
			private int commits;

			@Override
			protected void commit(final Connection connection) {
				super.commit(connection);
				if (++commits == 2)
					throw new IllegalStateException("connection lost");
			}
		}, 10);
		assertThrows(RuntimeException.class, command::run);
		final var failed = command.getLoadResult().entries().get(1);
		assertEquals(Status.FAILED, failed.status());
		assertEquals(null, failed.committedRows());
	}

	@Test
	void invalidConfigurationStartsNothing() {
		final var command = configure(new GenerateDataInsertCommand(), 10);
		command.run();
		final var configs = new java.util.HashMap<>(command.getTableConfigs());
		configs.put("MISSING", List.of(config("MISSING", 1)));
		command.setTableConfigs(configs);
		assertThrows(RuntimeException.class, command::run);
		assertTrue(command.getLoadResult().entries().isEmpty());
	}

	@Test
	void planCountsWithoutInserting() throws Exception {
		final var command = configure(new GenerateDataInsertCommand(), 10);
		final var child = config("T3", 1);
		child.setStartValueSql("SELECT ID FROM LOADS.\"T2\"");
		final var configs = new java.util.HashMap<>(command.getTableConfigs());
		configs.put("T3", List.of(child));
		command.setTableConfigs(configs);
		final var plan = command.plan();
		assertEquals(Arrays.asList(20L, 10L, null), plan.entries().stream().map(Entry::plannedRows).toList());
		assertEquals(List.of(Status.NOT_STARTED, Status.NOT_STARTED, Status.NOT_STARTED), states(plan));
		try (var connection = dataSource.getConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT COUNT(*) FROM LOADS.T1")) {
			rows.next();
			assertEquals(0, rows.getInt(1));
		}
		// The same command loads afterwards.
		command.run();
		assertEquals(10L, command.getLoadResult().entries().get(2).committedRows());
	}

	@Test
	void templatesFromSchemaXmlAreCreatedForTheSelectedTables() throws Exception {
		final var names = new ArrayList<String>();
		final var catalog = new dev.sqlapp.data.schemas.Catalog("C");
		catalog.setProductName("HSQL Database Engine");
		for (final String schemaName : List.of("A", "B")) {
			final var schema = new Schema(schemaName);
			catalog.getSchemas().add(schema);
			for (final String tableName : List.of("SAME", schemaName + "1")) {
				final var table = new Table(tableName);
				table.getColumns().add(new Column("ID").setDataType(DataType.INT).setNotNull(true));
				schema.getTables().add(table);
			}
		}
		final File xml = new File(testProjectDir, "schema.xml");
		catalog.writeXml(xml);
		final var command = new GenerateDataConfigCommand() {
			@Override
			protected void doRunAfter(final List<File> files) {
				files.forEach(file -> names.add(file.getName()));
			}
		};
		command.setTargetFile(xml);
		command.setOutputDirectory(new File(testProjectDir, "templates"));
		command.setIncludeTables("A.SAME", "B.B1");
		command.run();
		// The name stays the one that a run for all tables gives.
		assertEquals(List.of("A.SAME.xlsx", "B1.xlsx"), names);
		assertFalse(new File(testProjectDir, "templates/A1.xlsx").exists());
	}
}
