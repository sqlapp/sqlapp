/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test.postgres;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.StringReader;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Operator;
import dev.sqlapp.data.schemas.SchemaUtils;

/** Operators read from the server, restored from XML and created again. */
class PostgresOperatorRoundTripDockerTest {

	private static final String OPERATORS = "SELECT concat_ws('|', o.oprnamespace::regnamespace, o.oprname, "
			+ "o.oprleft::regtype, o.oprright::regtype, o.oprcode, o.oprcom::regoperator, o.oprnegate::regoperator, "
			+ "o.oprrest, o.oprjoin, o.oprcanhash, o.oprcanmerge) FROM pg_operator o "
			+ "WHERE o.oprnamespace::regnamespace::text IN ('app', '\"Odd s\"', 'public') ORDER BY 1";

	@ParameterizedTest
	@ValueSource(strings = { "postgres:10.23-bullseye", "postgres:18.4" })
	void readsAndRecreates(String image) throws Exception {
		try (PostgreSQLContainer container = new PostgreSQLContainer(image)) {
			container.start();
			try (Connection connection = container.createConnection("");
					Statement statement = connection.createStatement()) {
				int count = 6;
				for (String sql : List.of("CREATE SCHEMA app", "CREATE SCHEMA \"Odd s\"",
						"CREATE TYPE \"Odd s\".\"Mood\" AS ENUM ('a')",
						"CREATE FUNCTION \"Odd s\".\"Same\"(int, int) RETURNS bool LANGUAGE sql IMMUTABLE AS 'SELECT $1 = $2'",
						"CREATE FUNCTION app.less(int, int) RETURNS bool LANGUAGE sql IMMUTABLE AS 'SELECT $1 < $2'",
						"CREATE FUNCTION app.empty(int[]) RETURNS bool LANGUAGE sql IMMUTABLE AS 'SELECT $1 IS NULL'",
						"CREATE FUNCTION app.has(\"Odd s\".\"Mood\", \"Odd s\".\"Mood\"[]) RETURNS bool LANGUAGE sql "
								+ "IMMUTABLE AS 'SELECT $1 = ANY ($2)'",
						"CREATE OPERATOR app.=== (PROCEDURE = \"Odd s\".\"Same\", LEFTARG = int, RIGHTARG = int, "
								+ "COMMUTATOR = OPERATOR(app.===), NEGATOR = OPERATOR(app.!==), RESTRICT = eqsel, "
								+ "JOIN = eqjoinsel, HASHES, MERGES)",
						"CREATE OPERATOR app.!== (PROCEDURE = app.less, LEFTARG = int, RIGHTARG = int, "
								+ "NEGATOR = OPERATOR(app.===), RESTRICT = neqsel, JOIN = neqjoinsel)",
						"CREATE OPERATOR app.<<< (PROCEDURE = app.less, LEFTARG = int, RIGHTARG = int, "
								+ "COMMUTATOR = OPERATOR(\"Odd s\".>>>))",
						"CREATE OPERATOR \"Odd s\".>>> (PROCEDURE = app.less, LEFTARG = int, RIGHTARG = int, "
								+ "COMMUTATOR = OPERATOR(app.<<<))",
						"CREATE OPERATOR app.!!! (PROCEDURE = app.empty, RIGHTARG = int[])",
						"CREATE OPERATOR app.~~~ (PROCEDURE = app.has, LEFTARG = \"Odd s\".\"Mood\", "
								+ "RIGHTARG = \"Odd s\".\"Mood\"[])")) {
					statement.execute(sql);
				}
				if (connection.getMetaData().getDatabaseMajorVersion() < 14) {
					statement.execute("CREATE OPERATOR app.### (PROCEDURE = app.empty, LEFTARG = int[])");
					count++;
				}
				List<String> before = rows(statement);
				assertEquals(count, before.size(), before.toString());

				var dialect = DialectResolver.getInstance().getDialect(connection);
				var reader = dialect.getCatalogReader();
				reader.setCatalogName(connection.getCatalog());
				Catalog read = reader.getAllFull(connection).stream()
						.filter(c -> connection(connection).equals(c.getName())).findFirst().orElseThrow();
				Catalog catalog = SchemaUtils.readXml(new StringReader(read.asXml()));
				var registry = dialect.createSqlFactoryRegistry();
				registry.getOptions().setDecorateSchemaName(true);
				execute(statement, registry, catalog, SqlType.DROP);
				assertEquals(List.of(), rows(statement));
				execute(statement, registry, catalog, SqlType.CREATE);
				assertEquals(before, rows(statement));
			}
		}
	}

	private static void execute(Statement statement, SqlFactoryRegistry registry, Catalog catalog, SqlType type) {
		for (String schema : List.of("app", "Odd s")) {
			for (Operator operator : catalog.getSchemas().get(schema).getOperators()) {
				for (SqlOperation operation : registry.createSql(operator, type)) {
					try {
						statement.execute(operation.getSqlText());
					} catch (SQLException e) {
						throw new AssertionError(operation.getSqlText(), e);
					}
				}
			}
		}
	}

	private static String connection(Connection connection) {
		try {
			return connection.getCatalog();
		} catch (SQLException e) {
			throw new IllegalStateException(e);
		}
	}

	private static List<String> rows(Statement statement) throws SQLException {
		List<String> result = new ArrayList<>();
		try (ResultSet rs = statement.executeQuery(OPERATORS)) {
			while (rs.next()) {
				result.add(rs.getString(1));
			}
		}
		return result;
	}
}
