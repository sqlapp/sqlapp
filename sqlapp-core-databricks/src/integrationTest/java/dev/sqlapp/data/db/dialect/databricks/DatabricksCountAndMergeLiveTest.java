/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.databricks;

import static dev.sqlapp.data.db.dialect.databricks.DatabricksLiveSupport.env;
import static dev.sqlapp.data.db.dialect.databricks.DatabricksLiveSupport.withSchema;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.PrintWriter;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.logging.Logger;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.client.DbId;
import dev.sqlapp.jdbc.client.DbTable;
import dev.sqlapp.jdbc.client.SqlappJdbcClient;
import dev.sqlapp.jdbc.sql.JdbcHandler;
import dev.sqlapp.jdbc.sql.SqlConverter;

/**
 * Live verification of Databricks {@code getCountSqlSyntax()} and single-row
 * {@code MERGE} behavior on a SQL Warehouse in a disposable schema.
 */
class DatabricksCountAndMergeLiveTest {

	@DbTable("jc_dbx_item")
	public record Item(@DbId int id, String code, String name) {
	}

	private static DataSource dataSource() {
		final Properties p = new Properties();
		p.setProperty("httpPath", env("HTTP_PATH"));
		p.setProperty("AuthMech", "3");
		p.setProperty("UID", "token");
		p.setProperty("PWD", env("TOKEN"));
		p.setProperty("LogLevel", "0");
		final String url = "jdbc:databricks://" + env("HOST") + ":443";
		return new DataSource() {
			@Override
			public Connection getConnection() throws SQLException {
				return DriverManager.getConnection(url, p);
			}

			@Override
			public Connection getConnection(final String user, final String password) throws SQLException {
				throw new SQLFeatureNotSupportedException();
			}

			@Override
			public PrintWriter getLogWriter() {
				return null;
			}

			@Override
			public void setLogWriter(final PrintWriter out) {
			}

			@Override
			public void setLoginTimeout(final int seconds) {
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
			public <T> T unwrap(final Class<T> type) throws SQLException {
				throw new SQLException("not a wrapper");
			}

			@Override
			public boolean isWrapperFor(final Class<?> type) {
				return false;
			}
		};
	}

	@Test
	void verifiesCountSqlSyntaxAndSingleRowMergeOnLiveWarehouse() throws Exception {
		withSchema((connection, dialect, disposable) -> {
			assertEquals(NativeUpsertStrategy.MERGE_STATEMENT, dialect.getNativeUpsertStrategy());
			assertNotNull(dialect.getCountSqlSyntax());

			final Table table = new Table("jc_dbx_item");
			table.setCatalogName(disposable.getCatalogName());
			table.setSchemaName(disposable.getName());
			table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
			table.getColumns().add(new Column("code").setDataType(DataType.VARCHAR).setNotNull(true));
			table.getColumns().add(new Column("name").setDataType(DataType.VARCHAR));
			table.setPrimaryKey("pk_jc_dbx_item", table.getColumns().get("id"));

			final Schema schema = new Schema(disposable.getName()).setCatalogName(disposable.getCatalogName());
			schema.getTables().add(table);
			final Catalog catalog = new Catalog(disposable.getCatalogName());
			catalog.getSchemas().add(schema);

			final var registry = dialect.createSqlFactoryRegistry();
			try (Statement st = connection.createStatement()) {
				for (final SqlOperation op : registry.createSql(table, SqlType.CREATE)) {
					st.execute(op.getSqlText());
				}
			}

			// 1. Verify single-row MERGE SQL (insert then update) via JdbcHandler and check JDBC update count.
			final List<SqlOperation> mergeOps = registry.createSql(table, SqlType.MERGE);
			assertEquals(1, mergeOps.size());
			final String mergeSql = mergeOps.get(0).getSqlText();
			final var mergeNode = new SqlConverter().parseSql(dialect, new ParametersContext(), mergeSql);
			new JdbcHandler(mergeNode).execute(connection, Map.of("id", 1, "code", "E1", "name", "first"));
			new JdbcHandler(mergeNode).execute(connection, Map.of("id", 1, "code", "E1", "name", "updated"));
			new JdbcHandler(mergeNode).execute(connection, Map.of("id", 2, "code", "E2", "name", "b"));
			new JdbcHandler(mergeNode).execute(connection, Map.of("id", 3, "code", "E3", "name", "c"));

			// Also verify PreparedStatement.executeUpdate() returns 1 on both INSERT and UPDATE branches.
			final String tableName = dialect.getObjectFullName(disposable.getCatalogName(), disposable.getName(),
					"jc_dbx_item");
			try (PreparedStatement ps = connection.prepareStatement("MERGE INTO " + tableName
					+ " AS target_ USING (SELECT ? AS `id`, ? AS `code`, ? AS `name`) AS source_"
					+ " ON (target_.`id` = source_.`id`)"
					+ " WHEN MATCHED THEN UPDATE SET `code` = source_.`code`, `name` = source_.`name`"
					+ " WHEN NOT MATCHED THEN INSERT (`id`, `code`, `name`) VALUES (source_.`id`, source_.`code`, source_.`name`)")) {
				ps.setInt(1, 4);
				ps.setString(2, "E4");
				ps.setString(3, "four");
				assertEquals(1, ps.executeUpdate());

				ps.setInt(1, 4);
				ps.setString(2, "E4");
				ps.setString(3, "four-updated");
				assertEquals(1, ps.executeUpdate());
			}

			// 2. Verify CountSqlSyntax end-to-end via SqlappJdbcClient.query().count().
			final SqlappJdbcClient client = SqlappJdbcClient.builder(dataSource()).schema(catalog).register(Item.class)
					.build();
			assertEquals(4L, client.sql("SELECT `id` FROM " + tableName + " ORDER BY `id`").query().count());
			assertEquals(1L, client.sql("SELECT `id` FROM " + tableName
					+ " WHERE `code` = 'E1' AND `name` <> 'x\\' ORDER BY' ORDER BY `id`").query().count());
			assertEquals(2L, client.sql("SELECT /* outer /* inner ORDER BY */ */ `id` FROM " + tableName
					+ " WHERE `id` <= 2 ORDER BY `id`").query().count());

			final String withClause = "WITH d AS (SELECT `id` FROM " + tableName + " WHERE `id` >= /*min*/0)\n";
			final String main = "SELECT `id` FROM d WHERE `id` <= /*max*/0 ORDER BY `id`";
			for (final String sql : List.of(withClause + main, withClause + "/*%count*/\n" + main)) {
				final var query = client.sql(sql).param("min", 2).param("max", 3).query();
				assertEquals(2, query.list().size(), sql);
				assertEquals(2L, query.count(), sql);
			}
			assertEquals("updated",
					client.sql("SELECT `name` FROM " + tableName + " WHERE `id` = 1").query(String.class).single());
		});
	}
}
