/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.opengauss;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.sql.JdbcHandler;
import dev.sqlapp.jdbc.sql.SqlConverter;

/** The generated single-row MERGE in databases of every compatibility. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OpenGaussMergeTest {
	private final OpenGaussTestDatabase opengauss = new OpenGaussTestDatabase();

	@BeforeAll
	void start() throws Exception {
		opengauss.start();
	}

	@AfterAll
	void stop() {
		opengauss.stop();
	}

	@ParameterizedTest
	@ValueSource(strings = { OpenGaussTestDatabase.PG_DATABASE, OpenGaussTestDatabase.A_DATABASE,
			OpenGaussTestDatabase.B_DATABASE, OpenGaussTestDatabase.C_DATABASE })
	void insertsAndUpdatesOneRow(String database) throws SQLException {
		try (Connection connection = opengauss.connect(database, "")) {
			assumeTrue(!database.equals(OpenGaussTestDatabase.B_DATABASE) || hasDolphin(connection),
					"the server has no dolphin extension");
			Dialect dialect = DialectResolver.getInstance().getDialect(connection);
			Table table = new Table("merge_t");
			table.setDialect(dialect);
			table.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
			table.getColumns().add(new Column("code").setDataType(DataType.VARCHAR).setLength(10));
			table.getColumns().add(new Column("amount").setDataType(DataType.DECIMAL).setLength(10).setScale(2));
			table.getColumns().add(new Column("at_time").setDataType(DataType.TIMESTAMP).setLength(3));
			table.setPrimaryKey("pk_merge_t", table.getColumns().get("id"));
			create(connection, dialect, table);
			Timestamp time = Timestamp.valueOf("2026-01-02 03:04:05.12");
			merge(connection, dialect, table, 1, null, null, null);
			merge(connection, dialect, table, 2, "two", new BigDecimal("12.34"), time);
			assertEquals(Arrays.asList(null, null, null), read(connection, 1));
			assertEquals(List.of("two", new BigDecimal("12.34"), time), read(connection, 2));
			merge(connection, dialect, table, 1, "0123456789", new BigDecimal("-99999999.99"), time);
			merge(connection, dialect, table, 2, null, null, null);
			assertEquals(List.of("0123456789", new BigDecimal("-99999999.99"), time), read(connection, 1));
			assertEquals(Arrays.asList(null, null, null), read(connection, 2));
			assertThrows(SQLException.class,
					() -> merge(connection, dialect, table, 1, "longer than ten", null, null));
			assertEquals("0123456789", read(connection, 1).getFirst());

			// Nothing but the key: there is no column to update
			Table keys = new Table("merge_k");
			keys.setDialect(dialect);
			keys.getColumns().add(new Column("id").setDataType(DataType.INT).setNotNull(true));
			keys.setPrimaryKey("pk_merge_k", keys.getColumns().get("id"));
			create(connection, dialect, keys);
			for (int id : new int[] { 1, 1, 2 }) {
				merge(connection, dialect, keys, id);
			}
			try (var statement = connection.createStatement();
					var rows = statement.executeQuery("SELECT COUNT(*) FROM merge_k")) {
				rows.next();
				assertEquals(2, rows.getInt(1));
			}
		}
	}

	private static boolean hasDolphin(Connection connection) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT 1 FROM pg_extension WHERE extname = 'dolphin'")) {
			return rows.next();
		}
	}

	private static void create(Connection connection, Dialect dialect, Table table) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute("DROP TABLE IF EXISTS " + table.getName());
			for (SqlOperation operation : dialect.createSqlFactoryRegistry().createSql(table, SqlType.CREATE)) {
				statement.execute(operation.getSqlText());
			}
		}
	}

	private static void merge(Connection connection, Dialect dialect, Table table, Object... values)
			throws SQLException {
		Map<String, Object> context = new LinkedHashMap<>();
		for (int i = 0; i < values.length; i++) {
			context.put(table.getColumns().get(i).getName(), values[i]);
		}
		for (SqlOperation operation : dialect.createSqlFactoryRegistry().createSql(table, SqlType.MERGE)) {
			try {
				new JdbcHandler(new SqlConverter().parseSql(dialect, new ParametersContext(), operation.getSqlText()))
						.execute(connection, context);
			} catch (SQLException e) {
				throw new SQLException(e.getMessage() + " in\n" + operation.getSqlText(), e);
			}
		}
	}

	private static List<Object> read(Connection connection, int id) throws SQLException {
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT code, amount, at_time FROM merge_t WHERE id = " + id)) {
			rows.next();
			return Arrays.asList(rows.getString(1), rows.getBigDecimal(2), rows.getTimestamp(3));
		}
	}
}
