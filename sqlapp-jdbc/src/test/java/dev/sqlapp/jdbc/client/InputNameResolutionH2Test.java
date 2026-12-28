/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

class InputNameResolutionH2Test {
	@DbTable("swapped")
	public record Swapped(@DbId Integer id, @DbColumn("code") String name, @DbColumn("name") String code,
			@DbColumn("display_name") String fullName) {
	}

	@DbTable("swapped")
	public record CollidingKey(@DbId @DbColumn("id") Integer key, @DbColumn("code") String id,
			@DbColumn("name") String name, @DbColumn("display_name") String fullName) {
	}

	@TempDir
	Path directory;
	private TestDatabase database;
	private SqlappJdbcClient jdbc;
	private Table table;
	private final Swapped row = new Swapped(1, "C", "N", "Full");

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		database.execute("CREATE TABLE \"swapped\" (\"id\" INT PRIMARY KEY, \"code\" VARCHAR(40),"
				+ " \"name\" VARCHAR(40), \"display_name\" VARCHAR(40))");
		table = new Table("swapped");
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		for (final String name : List.of("code", "name", "display_name"))
			table.getColumns().add(new Column(name).setDataType(DataType.VARCHAR).setLength(40));
		table.setPrimaryKey("pk_swapped", table.getColumns().get("id"));
		jdbc = SqlappJdbcClient.builder(database).schema(table).register(Swapped.class).build();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.shutdown();
	}

	@Test
	void settingsRejectConflictingNamesBeforeWrites() throws Exception {
		final Path csv = directory.resolve("input.csv");
		Files.writeString(csv, "id,code,name,display_name\n1,C,N,Full\n");
		for (final String name : List.of("name", "code", "CODE")) {
			assertAmbiguous(() -> jdbc.importFile(csv).into(Swapped.class).updateColumns(name).update());
			assertAmbiguous(() -> jdbc.importFile(csv).into(Swapped.class).matchKey(name).merge());
			assertAmbiguous(() -> jdbc.importFile(csv).into(Swapped.class).mapColumn("name", name).insert());
			assertAmbiguous(() -> jdbc.importFile(csv).into(Swapped.class).trim(name).insert());
			assertAmbiguous(() -> jdbc.bulkInto(Swapped.class).from(List.of(row)).columns("id", name).insert());
			assertAmbiguous(() -> jdbc.bulkInto(Swapped.class).from(List.of(row)).updateColumns(name).update());
			assertAmbiguous(() -> jdbc.bulkInto(Swapped.class).from(List.of(row)).matchKey(name).merge());
			assertAmbiguous(() -> jdbc.exportTable(Swapped.class).columns(name).to(directory.resolve(name + ".csv")));
		}
		assertTrue(jdbc.find(Swapped.class, 1).isEmpty());
	}

	@Test
	void primaryKeyEligibilityUsesResolvedColumnsWithoutResolvingThemAgain() {
		final var client = SqlappJdbcClient.builder(database).schema(table).register(CollidingKey.class).build();
		final var value = new CollidingKey(1, "C", "N", "Full");
		client.insert(value);
		final Path csv = directory.resolve("key.csv");
		final var exported = client.exportTable(CollidingKey.class).to(csv);
		for (final var operation : List.of(ImportOperation.UPDATE, ImportOperation.MERGE)) {
			assertTrue(exported.eligibility().stream().anyMatch(
					e -> e.operation() == operation && e.matchKey().equals(List.of("id")) && e.blockers().isEmpty()));
		}
		client.importFile(csv).into(CollidingKey.class).update();
		client.delete(value);
		client.importFile(csv).into(CollidingKey.class).merge();
		assertEquals(value, client.find(CollidingKey.class, 1).orElseThrow());
	}

	private static void assertAmbiguous(final org.junit.jupiter.api.function.Executable action) {
		assertTrue(assertThrows(IllegalArgumentException.class, action).getMessage().contains("Ambiguous"));
	}

	@Test
	void exportedHeadersStayColumnFirstAndRoundTrip() {
		jdbc.insert(row);
		final Path csv = directory.resolve("roundtrip.csv");
		jdbc.exportTable(Swapped.class).to(csv);
		jdbc.delete(row);
		jdbc.importFile(csv).into(Swapped.class).insert();
		assertEquals(row, jdbc.find(Swapped.class, 1).orElseThrow());
	}

	@Test
	void unambiguousColumnsAndPropertyAliasesStillWork() throws Exception {
		jdbc.bulkInto(Swapped.class).from(List.of(row)).columns("id", "fullName").insert();
		final Path csv = directory.resolve("aliases.csv");
		jdbc.exportTable(Swapped.class).columns("id", "fullName").to(csv);
		assertTrue(Files.readString(csv).startsWith("\"id\",\"display_name\""));
		jdbc.importFile(csv).into(Swapped.class).mapColumn("display_name", "fullName").updateColumns("fullName")
				.update();
		assertEquals("Full", jdbc.find(Swapped.class, 1).orElseThrow().fullName());
	}
}
