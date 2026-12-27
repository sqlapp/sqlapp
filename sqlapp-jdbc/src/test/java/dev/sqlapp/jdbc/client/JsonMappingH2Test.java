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

package dev.sqlapp.jdbc.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

class JsonMappingH2Test {
	record Body(String title, List<String> tags) {}
	@DbTable("document")
	record Document(@DbId int id, @DbJson Body body, @DbJson Map<String, Object> attributes) {}
	@DbTable("document")
	record Lenient(@DbId int id, @DbJson(ignoreUnknownProperties = true) Body body,
			@DbJson Map<String, Object> attributes) {}
	record Projection(@DbColumn("payload") @DbJson Body body) {}
	@DbTable("document")
	static class Bean {
		int id;
		@DbJson Body body;
		@DbJson Map<String, Object> attributes;
		Bean() {}
		Bean(int id, Body body, Map<String, Object> attributes) {
			this.id = id; this.body = body; this.attributes = attributes;
		}
	}

	TestDatabase database;
	Catalog catalog;
	SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		catalog = new Catalog();
		var schema = new Schema();
		catalog.getSchemas().add(schema);
		var table = new Table("document");
		schema.getTables().add(table);
		table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		table.getColumns().add(new Column("body").setDataType(DataType.JSON));
		table.getColumns().add(new Column("attributes").setDataType(DataType.JSON));
		table.setPrimaryKey("pk_document", table.getColumns().get("id"));
		WriteFixture.create(database, SqlappJdbcClient.builder(database).build().dialect(), catalog);
		jdbc = SqlappJdbcClient.builder(database).schema(catalog).register(Document.class, Bean.class, Lenient.class).build();
	}

	@AfterEach
	void close() throws Exception { database.shutdown(); }

	Document document(int id, String title) {
		return new Document(id, new Body(title, List.of("a")), Map.of("n", BigInteger.TEN));
	}

	@Test
	void generatedCrudBatchAndAliasedProjectionRoundTripWithoutDoubleEncoding() {
		jdbc.insert(document(1, "one"));
		assertEquals(document(1, "one"), jdbc.find(Document.class, 1).orElseThrow());
		jdbc.update(document(1, "two"));
		assertEquals(document(1, "two"), jdbc.find(Document.class, 1).orElseThrow());
		jdbc.merge(document(1, "three"));
		jdbc.merge(document(2, "four"));
		jdbc.batchInsert(List.of(document(3, "five"), document(4, "six")));
		assertEquals(document(1, "three"), jdbc.find(Document.class, 1).orElseThrow());
		assertEquals(document(4, "six"), jdbc.find(Document.class, 4).orElseThrow());
		assertEquals(new Projection(document(1, "three").body()),
				jdbc.sql("SELECT \"body\" AS \"payload\" FROM \"document\" WHERE \"id\" = 1")
						.query(Projection.class).single());
		try (var connection = database.getConnection(); var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT \"body\" FROM \"document\" WHERE \"id\" = 1")) {
			assertTrue(rows.next());
			assertTrue(rows.getString(1).startsWith("{"));
		} catch (java.sql.SQLException e) {
			throw new AssertionError(e);
		}
	}

	@Test
	void sqlNullJsonNullAndBeanQuery() throws Exception {
		jdbc.insert(new Document(1, null, Map.of()));
		assertNull(jdbc.find(Document.class, 1).orElseThrow().body());
		database.execute("UPDATE \"document\" SET \"body\" = JSON 'null'");
		var bean = jdbc.sql("SELECT * FROM \"document\"").query(Bean.class).single();
		assertNull(bean.body);
		assertEquals(Map.of(), bean.attributes);
	}

	@Test
	void strictAndLenientQueriesAndBuilderOverride() throws Exception {
		database.execute("INSERT INTO \"document\" VALUES (1, JSON '{\"title\":\"x\",\"future\":1}', JSON '{}')");
		var error = assertThrows(ResultMappingException.class, () -> jdbc.find(Document.class, 1));
		assertTrue(error.getMessage().contains("future"));
		assertEquals(new Body("x", null), jdbc.find(Lenient.class, 1).orElseThrow().body());
		var overridden = SqlappJdbcClient.builder(database).schema(catalog)
				.register(EntityMapping.of(Document.class).json("body", true)).build();
		assertEquals(new Body("x", null), overridden.find(Document.class, 1).orElseThrow().body());
		var strict = SqlappJdbcClient.builder(database).schema(catalog)
				.register(EntityMapping.of(Lenient.class).json("body", false)).build();
		assertThrows(ResultMappingException.class, () -> strict.find(Lenient.class, 1));
	}

	@Test
	void treeInsertAndSessionReadUpdateUseTheSameConversion() {
		jdbc.insertTree(new Bean(1, new Body("tree", List.of()), Map.of("n", BigInteger.ONE)));
		assertEquals("tree", jdbc.find(Bean.class, 1).orElseThrow().body.title());
		jdbc.execute(Bean.class, session -> {
			session.select(Bean.class, "SELECT * FROM \"document\"", Map.of());
			assertTrue(session.next(Bean.class));
			Bean bean = session.getEntity(Bean.class);
			assertEquals("tree", bean.body.title());
			bean.body = new Body("updated", List.of("session"));
			session.update(bean);
		});
		assertEquals(new Body("updated", List.of("session")), jdbc.find(Bean.class, 1).orElseThrow().body);
	}
	@DbTable("folder")
	static class Folder {
		int id;
		@DbChildren List<Page> pages;
		Folder() {}
		Folder(int id, Page page) { this.id = id; this.pages = List.of(page); }
	}
	@DbTable("page")
	static class Page {
		int id;
		Integer folderId;
		@DbJson Map<String, Body> body;
		Page() {}
		Page(int id, Map<String, Body> body) { this.id = id; this.body = body; }
	}

	@Test
	void childCursorAndChildUpdatesKeepTypedMaps() throws Exception {
		var schema = new Schema();
		var folder = new Table("folder");
		folder.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		folder.setPrimaryKey("pk_folder", folder.getColumns().get("id"));
		var page = new Table("page");
		page.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
		page.getColumns().add(new Column("folder_id").setDataType(DataType.INT));
		page.getColumns().add(new Column("body").setDataType(DataType.JSON));
		page.setPrimaryKey("pk_page", page.getColumns().get("id"));
		schema.getTables().add(folder);
		schema.getTables().add(page);
		page.getConstraints().addForeignKeyConstraint("fk_page_folder", page.getColumns().get("folder_id"),
				folder.getColumns().get("id"));
		var extra = new Catalog();
		extra.getSchemas().add(schema);
		WriteFixture.create(database, jdbc.dialect(), extra);
		var treeClient = SqlappJdbcClient.builder(database).schema(extra).register(Folder.class, Page.class).build();
		treeClient.insertTree(new Folder(1, new Page(10, Map.of("v1", new Body("child", List.of())))));
		treeClient.execute(Folder.class, session -> {
			session.select(Folder.class);
			session.select(Page.class);
			assertTrue(session.next(Folder.class));
			assertTrue(session.next(Page.class));
			Page selected = session.getEntity(Page.class);
			assertEquals("child", selected.body.get("v1").title());
			selected.body = Map.of("v2", new Body("changed", List.of()));
			session.update(selected);
		});
		assertEquals(Map.of("v2", new Body("changed", List.of())), treeClient.find(Page.class, 10).orElseThrow().body);
	}

	@Test
	void failedJsonBatchRetainsInputIndexAndRollbackFacts() {
		var bad = new Document(2, null, Map.of("bad", Double.NaN));
		var failure = assertThrows(WriteException.class, () -> jdbc.batchInsert(List.of(document(1, "valid"), bad)));
		assertEquals(WriteException.Reason.INVALID_INPUT, failure.getReason());
		assertTrue(failure.getMessage().contains("Input 1"));
		assertEquals(TransactionOutcome.ROLLED_BACK, failure.getResult().getTransactionOutcome());
		assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM \"document\"").query(Integer.class).single());
	}

}
