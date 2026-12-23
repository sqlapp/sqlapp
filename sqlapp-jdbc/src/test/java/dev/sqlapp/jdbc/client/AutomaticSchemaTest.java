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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

class AutomaticSchemaTest {
	@DbTable("account")
	public static class Account {
		public Long id;
		public String name;
		@DbVersion
		public Integer version;
	}

	public record OrderLine(int orderId, int lineNo, String name) {
	}

	@DbTable("root")
	public static class Root {
		public Long id;
		public String name;
		@DbChildren
		public List<Child> children = new ArrayList<>();
	}

	@DbTable("child")
	public static class Child {
		public Long id;
		public Long rootId;
		public String name;
	}

	private TestDatabase database;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		database.execute(
				"CREATE TABLE ACCOUNT (ID BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, NAME VARCHAR(40) UNIQUE, VERSION INT NOT NULL)",
				"CREATE TABLE ORDER_LINE (ORDER_ID INT, LINE_NO INT, NAME VARCHAR(40), PRIMARY KEY (ORDER_ID, LINE_NO))",
				"CREATE TABLE ROOT (ID BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, NAME VARCHAR(40))",
				"CREATE TABLE CHILD (ID BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, ROOT_ID BIGINT REFERENCES ROOT(ID), NAME VARCHAR(40))");
	}

	@AfterEach
	void tearDown() throws Exception {
		database.failing.clear();
		database.shutdown();
		assertEquals(database.opened.get(), database.closed.get());
	}

	private static Account account(final String name) {
		final Account account = new Account();
		account.name = name;
		return account;
	}

	@Test
	void discoversOnceAtBuildAndSupportsIdentityCrudAndOptimisticLocking() {
		final SqlappJdbcClient jdbc = SqlappJdbcClient.builder(database).register(Account.class).build();
		assertEquals(1, database.opened.get());
		final long metadataReads = metadataReads();
		assertTrue(metadataReads > 0);
		final Account account = account("first");
		jdbc.insert(account);
		assertNotNull(account.id);
		assertEquals(0, account.version);
		account.name = "changed";
		jdbc.update(account);
		assertEquals(1, account.version);
		assertEquals("changed", jdbc.find(Account.class, account.id).orElseThrow().name);
		jdbc.delete(account);
		assertTrue(jdbc.find(Account.class, account.id).isEmpty());
		assertEquals(metadataReads, metadataReads(), "operations must reuse the compiled Schema snapshot");
	}

	private long metadataReads() {
		return database.preparedSql.stream()
				.filter(sql -> sql.toUpperCase(java.util.Locale.ROOT).contains("INFORMATION_SCHEMA")).count();
	}

	@Test
	void conventionsCompositeKeysAndBatchWritesUseTheSameModel() {
		final SqlappJdbcClient jdbc = SqlappJdbcClient.builder(database).register(OrderLine.class).build();
		jdbc.batchInsert(List.of(new OrderLine(10, 1, "a"), new OrderLine(10, 2, "b")));
		assertEquals("b",
				jdbc.find(OrderLine.class, java.util.Map.of("orderId", 10, "lineNo", 2)).orElseThrow().name());
	}

	@Test
	void discoveredForeignKeysSupportTreeWrites() {
		final SqlappJdbcClient jdbc = SqlappJdbcClient.builder(database).register(Root.class, Child.class).build();
		final Root root = new Root();
		root.name = "parent";
		final Child child = new Child();
		child.name = "child";
		root.children.add(child);
		jdbc.insertTree(root);
		assertNotNull(root.id);
		assertNotNull(child.id);
		assertEquals(root.id, child.rootId);
		assertEquals(root.id, jdbc.sql("SELECT ROOT_ID FROM CHILD").query(Long.class).single());
	}

	@Test
	void discoveryQueryCountDoesNotGrowPerRegisteredTable() {
		SqlappJdbcClient.builder(database).register(Account.class).build();
		final int one = database.preparedSql.size();
		database.preparedSql.clear();
		SqlappJdbcClient.builder(database).register(Account.class, OrderLine.class, Root.class, Child.class).build();
		assertEquals(one, database.preparedSql.size());
	}

	@Test
	void explicitSchemaIsAuthoritativeAndDoesNotAccessDatabaseAtBuild() {
		final Table table = new Table("offline_account");
		table.getColumns().add(new Column("id").setDataType(DataType.BIGINT));
		table.getColumns().add(new Column("name").setDataType(DataType.VARCHAR).setLength(40));
		table.getColumns().add(new Column("version").setDataType(DataType.INT));
		table.setPrimaryKey("pk", table.getColumns().get("id"));
		final SqlappJdbcClient client = SqlappJdbcClient.builder(database).schema(table)
				.register(EntityMapping.of(Account.class).table("offline_account")).build();
		assertNotNull(client);
		assertEquals(0, database.opened.get());
		assertThrows(MappingException.class,
				() -> SqlappJdbcClient.builder(database).schema(new Catalog()).register(Account.class).build());
		assertThrows(MappingException.class,
				() -> SqlappJdbcClient.builder(database).schema(table).register(OrderLine.class).build());
		assertEquals(0, database.opened.get());
	}

	@Test
	void sqlOnlyClientsDoNotAcquireConnections() {
		SqlappJdbcClient.builder(database).build();
		assertEquals(0, database.opened.get());
	}

	@Test
	void ambiguousSchemasFailAndExplicitMappingResolvesThem() throws Exception {
		database.execute("CREATE SCHEMA OTHER",
				"CREATE TABLE OTHER.ACCOUNT (ID BIGINT PRIMARY KEY, NAME VARCHAR(40), VERSION INT)");
		final MappingException failure = assertThrows(MappingException.class,
				() -> SqlappJdbcClient.builder(database).register(Account.class).build());
		assertTrue(failure.getMessage().contains("ambiguous"), failure.getMessage());
		final SqlappJdbcClient jdbc = SqlappJdbcClient.builder(database)
				.register(EntityMapping.of(Account.class).schema("OTHER")).build();
		final Account account = account("explicit");
		account.id = 9L;
		jdbc.insert(account);
		assertEquals("explicit", jdbc.sql("SELECT NAME FROM OTHER.ACCOUNT").query(String.class).single());
	}

	@Test
	void explicitCatalogAndQuotedIdentifiersArePreserved() throws Exception {
		final String catalog;
		try (Connection connection = database.rawConnection()) {
			catalog = connection.getCatalog();
		}
		database.execute(
				"CREATE TABLE \"Odd.Table\" (\"id\" BIGINT PRIMARY KEY, \"name\" VARCHAR(40), \"version\" INT)");
		final SqlappJdbcClient jdbc = SqlappJdbcClient.builder(database)
				.register(EntityMapping.of(Account.class).table("Odd.Table").catalog(catalog).schema("PUBLIC")).build();
		final Account account = account("quoted");
		account.id = 11L;
		jdbc.insert(account);
		assertEquals("quoted", jdbc.find(Account.class, 11L).orElseThrow().name);
		assertThrows(MappingException.class, () -> SqlappJdbcClient.builder(database)
				.register(EntityMapping.of(Account.class).catalog("missing_catalog")).build());
	}

	@Test
	void unknownTablesAndMetadataFailuresFailAtBuildAndReleaseConnections() {
		assertThrows(MappingException.class, () -> SqlappJdbcClient.builder(database)
				.register(EntityMapping.of(Account.class).table("missing")).build());
		database.failing.add("prepareStatement");
		assertThrows(MappingException.class, () -> SqlappJdbcClient.builder(database).register(Account.class).build());
		assertEquals(database.opened.get(), database.closed.get());
	}

	@Test
	void borrowedConnectionIsNotCommittedRolledBackClosedOrChanged() throws Exception {
		try (Connection connection = database.getConnection()) {
			connection.setAutoCommit(false);
			database.events.clear();
			final SqlappJdbcClient jdbc = SqlappJdbcClient.builder(connection).register(Account.class).build();
			assertTrue(database.events.isEmpty(), database.events.toString());
			jdbc.insert(account("pending"));
			assertFalse(connection.isClosed());
			assertFalse(connection.getAutoCommit());
			connection.rollback();
		}
	}

	@Test
	void hsqlDiscoveryRetainsGeneratedIdentityAndKeys() throws Exception {
		final TestDatabase hsql = TestDatabase.hsql();
		try {
			hsql.execute(
					"CREATE TABLE ACCOUNT (ID BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, NAME VARCHAR(40), VERSION INT NOT NULL)");
			final SqlappJdbcClient jdbc = SqlappJdbcClient.builder(hsql).register(Account.class).build();
			final Account account = account("hsql");
			jdbc.insert(account);
			assertNotNull(account.id);
			assertEquals("hsql", jdbc.find(Account.class, account.id).orElseThrow().name);
		} finally {
			hsql.shutdown();
			assertEquals(hsql.opened.get(), hsql.closed.get());
		}
	}
}
