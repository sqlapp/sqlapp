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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.Table;

/**
 * Metadata requests over private H2 databases, including the full native
 * readers.
 */
class SqlMetadataTest {
	@DbTable("T")
	public static class Entity {
		public Long id;
		public String name;
	}

	private TestDatabase database;
	private SqlappJdbcClient jdbc;

	@BeforeEach
	void setUp() throws Exception {
		database = TestDatabase.h2();
		database.execute("CREATE SCHEMA APP",
				"CREATE TABLE APP.T (ID BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, NAME VARCHAR(40) UNIQUE)",
				"CREATE TABLE APP.CHILD (ID INT PRIMARY KEY, PARENT_ID BIGINT REFERENCES APP.T(ID))",
				"CREATE VIEW APP.NAMES AS SELECT NAME FROM APP.T", "CREATE SEQUENCE APP.SEQ START WITH 10");
		jdbc = SqlappJdbcClient.builder(database).build();
	}

	@AfterEach
	void tearDown() throws Exception {
		database.failing.clear();
		database.shutdown();
		assertEquals(database.opened.get(), database.closed.get());
	}

	@Test
	void selectingRequestsIsLazyAndValidatesNamesWithoutConnecting() {
		final var metadata = jdbc.metadata();
		metadata.catalog();
		metadata.schemas();
		metadata.schema("APP");
		metadata.schema("APP").table("T");
		metadata.table("T");
		assertThrows(IllegalArgumentException.class, () -> metadata.schema(" "));
		assertThrows(IllegalArgumentException.class, () -> metadata.table(""));
		assertThrows(NullPointerException.class, () -> metadata.table(null));
		assertEquals(0, database.opened.get());
	}

	@Test
	void readsTableDetailsAndAllowsReuseAsExplicitSchema() {
		final Table table = jdbc.metadata().schema("app").table("t").get();
		assertEquals("T", table.getName());
		assertEquals("APP", table.getSchemaName());
		assertNotNull(table.getPrimaryKeyConstraint());
		assertTrue(table.getColumns().get("ID").isIdentity());
		assertEquals(40, table.getColumns().get("NAME").getLength());
		assertNotNull(table.getParent());
		final int opened = database.opened.get();
		final SqlappJdbcClient mapped = SqlappJdbcClient.builder(database).schema(table).register(Entity.class).build();
		assertEquals(opened, database.opened.get(), "explicit model setup is offline");
		final Entity entity = new Entity();
		entity.name = "from metadata";
		mapped.insert(entity);
		assertNotNull(entity.id);
	}

	@Test
	void readsWholeSchemaIncludingViewsSequencesAndForeignKeys() {
		final Schema schema = jdbc.metadata().schema("APP").get();
		assertEquals("APP", schema.getName());
		assertEquals(2, schema.getTables().size());
		assertNotNull(schema.getViews().get("NAMES"));
		assertNotNull(schema.getSequences().get("SEQ"));
		assertEquals(1, schema.getTables().get("CHILD").getConstraints().getForeignKeyConstraints().size());
		assertNotNull(schema.getParent());
	}

	@Test
	void schemasAndCatalogReturnNativeModelCollections() throws Exception {
		final var schemas = jdbc.metadata().schemas().get();
		assertNotNull(schemas.get("APP"));
		assertEquals(2, schemas.get("APP").getTables().size());
		assertNotNull(schemas.getParent());
		final int opened = database.opened.get();
		SqlappJdbcClient.builder(database).schema(schemas).register(Entity.class).build();
		assertEquals(opened, database.opened.get());
		final var catalog = jdbc.metadata().catalog().get();
		assertNotNull(catalog.getSchemas().get("APP"));
		assertNotNull(catalog.getSchemas().get("APP").getViews().get("NAMES"));
		try (Connection connection = database.rawConnection()) {
			assertEquals(connection.getCatalog(), catalog.getName());
		}
	}

	@Test
	void getAlwaysReturnsFreshSnapshotsAndReflectsDatabaseChanges() throws Exception {
		final var request = jdbc.metadata().schema("APP").table("T");
		final Table first = request.get();
		database.execute("ALTER TABLE APP.T ADD EXTRA INT");
		final Table second = request.get();
		assertNotSame(first, second);
		assertEquals(2, first.getColumns().size());
		assertEquals(3, second.getColumns().size());
		second.setRemarks("local edit");
		assertFalse("local edit".equals(request.get().getRemarks()));
	}

	@Test
	void missingAndAmbiguousNamesAreReportedAndSchemaQualificationResolvesThem() throws Exception {
		assertEquals(MetadataException.Reason.NOT_FOUND,
				assertThrows(MetadataException.class, () -> jdbc.metadata().table("missing").get()).getReason());
		assertEquals(MetadataException.Reason.NOT_FOUND,
				assertThrows(MetadataException.class, () -> jdbc.metadata().schema("missing").get()).getReason());
		database.execute("CREATE SCHEMA OTHER", "CREATE TABLE OTHER.T (ID INT)");
		assertEquals(MetadataException.Reason.AMBIGUOUS,
				assertThrows(MetadataException.class, () -> jdbc.metadata().table("T").get()).getReason());
		assertEquals("APP", jdbc.metadata().schema("APP").table("T").get().getSchemaName());
	}

	@Test
	void literalNamesAreNotPatternsOrQualifiedSql() throws Exception {
		database.execute("CREATE TABLE APP.\"a.b_%\" (\"odd.column\" INT)");
		final Table table = jdbc.metadata().schema("APP").table("a.b_%").get();
		assertEquals("a.b_%", table.getName());
		assertNotNull(table.getColumns().get("odd.column"));
		assertThrows(MetadataException.class, () -> jdbc.metadata().table("APP.T").get());
	}

	@Test
	void readerFailuresReleaseConnectionAndKeepTheirCause() {
		database.failing.add("prepareStatement");
		final MetadataException failure = assertThrows(MetadataException.class,
				() -> jdbc.metadata().schema("APP").table("T").get());
		assertEquals(MetadataException.Reason.READ_FAILED, failure.getReason());
		assertNotNull(failure.getCause());
		assertTrue(failure.getSourceIdentity().contains("metadata:table"));
		assertEquals(database.opened.get(), database.closed.get());
	}

	@Test
	void borrowedConnectionRetainsItsCatalogAndTransactionForAllScopes() throws Exception {
		try (Connection connection = database.getConnection()) {
			connection.setAutoCommit(false);
			final String catalog = connection.getCatalog();
			final String schema = connection.getSchema();
			database.events.clear();
			final var metadata = SqlappJdbcClient.builder(connection).build().metadata();
			metadata.catalog().get();
			metadata.schemas().get();
			metadata.schema("APP").get();
			metadata.table("T").get();
			assertTrue(database.events.isEmpty(), database.events.toString());
			assertEquals(catalog, connection.getCatalog());
			assertEquals(schema, connection.getSchema());
			assertFalse(connection.isClosed());
			assertFalse(connection.getAutoCommit());
			connection.rollback();
		}
	}

	@Test
	void transactionBoundMetadataUsesTheExistingLease() {
		jdbc.useTransaction(tx -> {
			final int opened = database.opened.get();
			assertEquals("T", tx.metadata().schema("APP").table("T").get().getName());
			assertEquals(opened, database.opened.get());
		});
	}

	@Test
	void unsupportedReadersAreReported() {
		final var dialect = new com.sqlapp.data.db.dialect.h2.H2(() -> null) {
			@Override
			public com.sqlapp.data.db.metadata.CatalogReader getCatalogReader() {
				return null;
			}
		};
		final var client = SqlappJdbcClient.builder(database).dialect(dialect).build();
		assertEquals(MetadataException.Reason.UNSUPPORTED,
				assertThrows(MetadataException.class, () -> client.metadata().catalog().get()).getReason());
	}

	@Test
	void redundantNativeCatalogSwitchesAreSuppressedOnBorrowedConnections() throws Exception {
		try (Connection connection = database.getConnection()) {
			final Connection observed = (Connection) java.lang.reflect.Proxy.newProxyInstance(
					getClass().getClassLoader(), new Class<?>[] { Connection.class }, (proxy, method, args) -> {
						if (method.getName().equals("setCatalog")) {
							throw new AssertionError("must not mutate catalog");
						}
						try {
							return method.invoke(connection, args);
						} catch (final java.lang.reflect.InvocationTargetException e) {
							throw e.getCause();
						}
					});
			final var dialect = new com.sqlapp.data.db.dialect.h2.H2(() -> null) {
				@Override
				public boolean supportsCatalog() {
					return true;
				}
			};
			final var catalog = SqlappJdbcClient.builder(observed).dialect(dialect).build().metadata().catalog().get();
			assertEquals(connection.getCatalog(), catalog.getName());
			assertFalse(connection.isClosed());
		}
	}

	@Test
	void aReaderCannotSilentlySwitchToAnotherCatalog() {
		final var dialect = new com.sqlapp.data.db.dialect.h2.H2(() -> null) {
			@Override
			public boolean supportsCatalog() {
				return true;
			}

			@Override
			public com.sqlapp.data.db.metadata.CatalogReader getCatalogReader() {
				return new com.sqlapp.data.db.dialect.h2.metadata.H2CatalogReader(this) {
					@Override
					public String getCurrentCatalogName(final Connection connection) {
						return null;
					}

					@Override
					protected java.util.List<com.sqlapp.data.schemas.Catalog> doGetAll(final Connection connection,
							final com.sqlapp.data.parameter.ParametersContext context,
							final com.sqlapp.data.schemas.ProductVersionInfo version) {
						return java.util.List.of(new com.sqlapp.data.schemas.Catalog("OTHER"));
					}
				};
			}
		};
		final var client = SqlappJdbcClient.builder(database).dialect(dialect).build();
		assertEquals(MetadataException.Reason.UNSUPPORTED,
				assertThrows(MetadataException.class, () -> client.metadata().catalog().get()).getReason());
	}

	@Test
	void exactSchemaNamesWinAndAmbiguousCaseInsensitiveMatchesFail() throws Exception {
		database.execute("CREATE SCHEMA \"app\"");
		assertEquals("app", jdbc.metadata().schema("app").get().getName());
		assertEquals(MetadataException.Reason.AMBIGUOUS,
				assertThrows(MetadataException.class, () -> jdbc.metadata().schema("App").get()).getReason());
	}

	@Test
	void hsqlSupportsAllFourMetadataRequests() throws Exception {
		final TestDatabase hsql = TestDatabase.hsql();
		try {
			hsql.execute("CREATE TABLE T (ID INT PRIMARY KEY, NAME VARCHAR(20))");
			final var metadata = SqlappJdbcClient.builder(hsql).build().metadata();
			assertEquals("T", metadata.table("T").get().getName());
			assertNotNull(metadata.schema("PUBLIC").get().getTables().get("T"));
			assertNotNull(metadata.schemas().get().get("PUBLIC"));
			assertNotNull(metadata.catalog().get().getSchemas().get("PUBLIC"));
		} finally {
			hsql.shutdown();
			assertEquals(hsql.opened.get(), hsql.closed.get());
		}
	}
}
