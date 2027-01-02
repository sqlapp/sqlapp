/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.duckdb.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.DriverManager;
import java.util.Collection;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Type;

/** Runs on every driver version of {@code duckdbCompatibilityTest}. */
class DuckDbTypeAndSettingTest {

	@Test
	void recreatesNamedTypesFromSchemaXml() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:duckdb:");
				var statement = connection.createStatement()) {
			statement.execute("CREATE SCHEMA \"b c\"");
			statement.execute("CREATE TYPE \"b c\".mood AS ENUM ('sad', 'it''s')");
			statement.execute("CREATE TYPE \"b c\".\"T 1\" AS STRUCT(a INTEGER, \"b b\" ENUM('x', 'it''s'),"
					+ " c DECIMAL(10,2)[], d INTEGER[3], m MAP(VARCHAR, INTEGER))");
			statement.execute("CREATE TYPE \"b c\".alias AS VARCHAR");
			statement.execute("CREATE TYPE \"b c\".either AS UNION(n INTEGER, s VARCHAR)");
			statement.execute("COMMENT ON TYPE \"b c\".either IS 'it''s'");
			final var dialect = DialectResolver.getInstance().getDialect(connection);
			final var reader = dialect.getCatalogReader().getSchemaReader();
			assertEquals(1, reader.getDomainReader().getAllFull(connection).size());
			final Schema read = new Schema("b c");
			read.getTypes().addAll(reader.getTypeReader().getAllFull(connection));
			final Schema schema = SchemaUtils.readXml(new java.io.StringReader(read.asXml()));
			schema.setDialect(dialect);
			final var before = describe(schema.getTypes());
			assertEquals(3, before.size());
			assertTrue(before.contains("either=[UNION(n INTEGER, s VARCHAR)] it's"), before.toString());
			final var registry = dialect.createSqlFactoryRegistry();
			for (final SqlType action : List.of(SqlType.DROP, SqlType.CREATE)) {
				for (final var type : schema.getTypes()) {
					for (final var operation : registry.createSql(type, action)) {
						statement.execute(operation.getSqlText());
					}
				}
				assertEquals(action == SqlType.DROP ? List.of() : before,
						describe(reader.getTypeReader().getAllFull(connection)));
			}
		}
	}

	@Test
	void readsSettingsWithoutCredentials() throws Exception {
		try (var connection = DriverManager.getConnection("jdbc:duckdb:");
				var statement = connection.createStatement()) {
			statement.execute("SET default_null_order = 'nulls_first'");
			final var reader = DialectResolver.getInstance().getDialect(connection).getCatalogReader();
			final var settings = reader.getAllFull(connection).getFirst().getSettings();
			assertTrue(settings.get("default_null_order").getValue().toLowerCase().startsWith("nulls_first"));
			assertNotNull(settings.get("threads").getRemarks());
			assertFalse(settings.stream().anyMatch(s -> s.getName().contains("password")));
		}
	}

	private static List<String> describe(final Collection<Type> types) {
		return types.stream().map(t -> t.getName() + "=" + t.getStatement() + " " + t.getRemarks()).sorted().toList();
	}
}
