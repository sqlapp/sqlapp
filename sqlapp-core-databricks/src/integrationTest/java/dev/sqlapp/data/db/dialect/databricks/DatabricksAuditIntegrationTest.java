/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.databricks;

import static dev.sqlapp.data.db.dialect.databricks.DatabricksLiveSupport.env;
import static dev.sqlapp.data.db.dialect.databricks.DatabricksLiveSupport.withSchema;
import static org.junit.jupiter.api.Assertions.*;

import java.io.PrintWriter;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.*;
import dev.sqlapp.jdbc.client.*;

/**
 * sqlapp-jdbc audit values on a SQL Warehouse, in a new disposable schema: the
 * values set are the values stored.
 */
class DatabricksAuditIntegrationTest {

	@DbTable("aud_folder")
	public static class Folder {
		@DbId
		public int id;
		public String name;
		@DbCreatedAt
		public LocalDateTime createdAt;
		@DbUpdatedAt
		public LocalDateTime updatedAt;
		@DbCreatedBy
		public String createdBy;
		@DbUpdatedBy
		public String updatedBy;
		@DbChildren
		public List<Doc> docs = new ArrayList<>();

		public Folder() {
		}

		Folder(int id, String name) {
			this.id = id;
			this.name = name;
		}
	}

	@DbTable("aud_doc")
	public static class Doc {
		@DbId
		public int id;
		public Integer folderId;
		public String title;
		@DbCreatedAt
		public LocalDateTime createdAt;
		@DbUpdatedBy
		public String updatedBy;

		public Doc() {
		}

		Doc(int id, String title) {
			this.id = id;
			this.title = title;
		}
	}

	@DbTable("aud_zoned")
	public static class Zoned {
		@DbId
		public int id;
		@DbUpdatedAt
		public OffsetDateTime updatedAt;

		public Zoned() {
		}

		Zoned(int id) {
			this.id = id;
		}
	}

	static final class TestClock extends Clock {
		final AtomicReference<Instant> now = new AtomicReference<>();
		private final ZoneId zone;

		TestClock(ZoneId zone, String instant) {
			this.zone = zone;
			now.set(Instant.parse(instant));
		}

		@Override
		public ZoneId getZone() {
			return zone;
		}

		@Override
		public Clock withZone(ZoneId zone) {
			throw new UnsupportedOperationException();
		}

		@Override
		public Instant instant() {
			return now.get();
		}
	}

	/** New connections to the warehouse, as a pool would give them. */
	private static DataSource dataSource() {
		Properties p = new Properties();
		p.setProperty("httpPath", env("HTTP_PATH"));
		p.setProperty("AuthMech", "3");
		p.setProperty("UID", "token");
		p.setProperty("PWD", env("TOKEN"));
		p.setProperty("LogLevel", "0");
		String url = "jdbc:databricks://" + env("HOST") + ":443";
		return new DataSource() {
			@Override
			public Connection getConnection() throws SQLException {
				return DriverManager.getConnection(url, p);
			}

			@Override
			public Connection getConnection(String user, String password) throws SQLException {
				throw new SQLFeatureNotSupportedException();
			}

			@Override
			public PrintWriter getLogWriter() {
				return null;
			}

			@Override
			public void setLogWriter(PrintWriter out) {
			}

			@Override
			public void setLoginTimeout(int seconds) {
			}

			@Override
			public int getLoginTimeout() {
				return 0;
			}

			@Override
			public Logger getParentLogger() throws SQLFeatureNotSupportedException {
				throw new SQLFeatureNotSupportedException();
			}

			@Override
			public <T> T unwrap(Class<T> type) throws SQLException {
				throw new SQLException("not a wrapper");
			}

			@Override
			public boolean isWrapperFor(Class<?> type) {
				return false;
			}
		};
	}

	private static Column column(String name, DataType type) {
		return new Column(name).setDataType(type);
	}

	private static Schema tables(Schema schema) {
		Table folder = new Table("aud_folder");
		folder.getColumns().add(column("id", DataType.INT).setNotNull(true));
		folder.getColumns().add(column("name", DataType.VARCHAR));
		folder.getColumns().add(column("created_at", DataType.TIMESTAMP).setLength(6));
		folder.getColumns().add(column("updated_at", DataType.TIMESTAMP).setLength(6));
		folder.getColumns().add(column("created_by", DataType.VARCHAR));
		folder.getColumns().add(column("updated_by", DataType.VARCHAR));
		folder.setPrimaryKey("pk_aud_folder", folder.getColumns().get("id"));
		Table doc = new Table("aud_doc");
		doc.getColumns().add(column("id", DataType.INT).setNotNull(true));
		doc.getColumns().add(column("folder_id", DataType.INT).setNotNull(true));
		doc.getColumns().add(column("title", DataType.VARCHAR));
		doc.getColumns().add(column("created_at", DataType.TIMESTAMP).setLength(6));
		doc.getColumns().add(column("updated_by", DataType.VARCHAR));
		doc.setPrimaryKey("pk_aud_doc", doc.getColumns().get("id"));
		Table zoned = new Table("aud_zoned");
		zoned.getColumns().add(column("id", DataType.INT).setNotNull(true));
		zoned.getColumns().add(column("updated_at", DataType.TIMESTAMP_WITH_TIMEZONE).setLength(6));
		zoned.setPrimaryKey("pk_aud_zoned", zoned.getColumns().get("id"));
		schema.getTables().add(folder);
		schema.getTables().add(doc);
		schema.getTables().add(zoned);
		doc.getConstraints().addForeignKeyConstraint("fk_aud_doc", doc.getColumns().get("folder_id"),
				folder.getColumns().get("id"));
		return schema;
	}

	@Test
	void auditValuesAreTheStoredValues() throws Exception {
		withSchema((connection, dialect, disposable) -> {
			Schema schema = tables(new Schema(disposable.getName()).setCatalogName(disposable.getCatalogName()));
			Catalog catalog = new Catalog(disposable.getCatalogName());
			catalog.getSchemas().add(schema);
			try (Statement statement = connection.createStatement()) {
				for (Table table : schema.getTables()) {
					for (SqlOperation operation : dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE)) {
						System.out.println("DDL " + operation.getSqlText());
						statement.execute(operation.getSqlText());
					}
				}
			}
			TestClock clock = new TestClock(ZoneOffset.ofHours(9), "2026-12-25T01:02:03.999999789Z");
			AtomicReference<String> actor = new AtomicReference<>("alice");
			SqlappJdbcClient client = SqlappJdbcClient.builder(dataSource()).schema(catalog).auditClock(clock)
					.auditActorProvider(actor::get).register(Folder.class, Doc.class, Zoned.class).build();
			System.out.println("DIALECT " + client.dialect());

			Folder folder = new Folder(1, "one");
			WriteResult<Folder> inserted = client.insert(folder);
			System.out.println("INSERT outcome=" + inserted.getTransactionOutcome() + " created=" + folder.createdAt);
			Folder stored = client.find(Folder.class, 1).orElseThrow();
			assertEquals(folder.createdAt, stored.createdAt, "created time as stored");
			assertEquals(folder.updatedAt, stored.updatedAt);
			assertEquals("alice", stored.createdBy);
			assertEquals("alice", stored.updatedBy);

			clock.now.set(Instant.parse("2026-12-25T05:06:07.000000501Z"));
			actor.set("bob");
			stored.name = "two";
			client.update(stored);
			Folder updated = client.find(Folder.class, 1).orElseThrow();
			assertEquals(folder.createdAt, updated.createdAt, "an update keeps the created time");
			assertEquals(stored.updatedAt, updated.updatedAt);
			assertEquals(LocalDateTime.parse("2026-12-25T14:06:07.000001"), updated.updatedAt);
			assertEquals("bob", updated.updatedBy);

			// The driver keeps autoCommit=true, so the tree executor refuses before any SQL.
			Folder tree = new Folder(2, "tree");
			tree.docs.add(new Doc(20, "a"));
			RuntimeException refused = assertThrows(RuntimeException.class, () -> client.insertTree(tree));
			System.out.println("TREE_REFUSED " + refused.getClass().getName() + ": " + refused.getMessage());
			assertTrue(client.find(Folder.class, 2).isEmpty(), "nothing written");

			Zoned zoned = new Zoned(3);
			client.insert(zoned);
			Zoned zonedRead = client.find(Zoned.class, 3).orElseThrow();
			assertEquals(zoned.updatedAt.toInstant(), zonedRead.updatedAt.toInstant(), "the instant as stored");
			System.out.println("AUDIT_ZONED written=" + zoned.updatedAt + " read=" + zonedRead.updatedAt);
		});
	}
}
