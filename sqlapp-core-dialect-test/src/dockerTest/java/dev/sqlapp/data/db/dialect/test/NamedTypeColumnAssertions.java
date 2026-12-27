/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.DialectResolver;
import dev.sqlapp.data.db.metadata.ReaderOptions;
import dev.sqlapp.data.db.metadata.TypeColumnReader;
import dev.sqlapp.data.schemas.AbstractColumn;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.TypeColumn;

/**
 * Verifies the names that PostgreSQL column readers give to columns of
 * user-defined types against the names that the server itself reports.
 */
public final class NamedTypeColumnAssertions {
	private static final String TABLES = "named_type_tables";

	private NamedTypeColumnAssertions() {
	}

	/**
	 * @param quote     the character that quotes an identifier in the session
	 * @param mixedCase whether quoted names keep upper case; dolphin folds the
	 *                  schema of a type to lower case even inside quotes
	 * @param attributes reads the attributes of the composite types; null reads
	 *                  them with the schema
	 */
	public static void verify(final Connection connection, final char quote, final boolean mixedCase,
			final Function<Dialect, TypeColumnReader> attributes)
			throws SQLException {
		final String typeSchema = mixedCase ? "Named Types" : "named types";
		final String moodName = mixedCase ? "Mood" : "mood type";
		final String addressName = mixedCase ? "Address" : "address type";
		final String types = quote + typeSchema + quote + ".";
		final String mood = types + quote + moodName + quote;
		final String address = types + quote + addressName + quote;
		try (var statement = connection.createStatement()) {
			statement.execute("CREATE SCHEMA " + quote + typeSchema + quote);
			statement.execute("CREATE SCHEMA " + TABLES);
			statement.execute("CREATE TYPE " + mood + " AS ENUM ('sad','ok')");
			statement.execute("CREATE DOMAIN " + types + "code AS varchar(10)");
			statement.execute("CREATE TYPE " + address + " AS (city varchar(20), mood " + mood + ", code " + types
					+ "code, moods " + mood + "[])");
			statement.execute("CREATE TABLE " + TABLES + ".t (id integer, mood " + mood + ", moods " + mood
					+ "[], code " + types + "code, address " + address + ", addresses " + address
					+ "[], label varchar(5), numbers integer[], location point)");
			statement.execute("CREATE VIEW " + TABLES + ".v AS SELECT mood, code, address FROM " + TABLES + ".t");
		}
		final var dialect = DialectResolver.getInstance().getDialect(connection);
		final Schema tables = read(dialect, connection, TABLES);
		final var table = tables.getTables().get("t");
		assertNotNull(table);
		assertEquals(9, table.getColumns().size(), "a join must not drop or repeat a column");
		final Map<String, String> named = serverNames(connection, TABLES, "t");
		for (final String name : new String[] { "mood", "moods", "code", "address", "addresses" }) {
			verify(named.get(name), table.getColumns().get(name));
		}
		assertEquals(1, table.getColumns().get("moods").getArrayDimension());
		assertEquals(1, table.getColumns().get("addresses").getArrayDimension());
		assertEquals(5L, table.getColumns().get("label").getLength());
		assertEquals(1, table.getColumns().get("numbers").getArrayDimension());
		final var view = tables.getViews().get("v");
		assertNotNull(view);
		assertEquals(3, view.getColumns().size());
		final Map<String, String> viewNames = serverNames(connection, TABLES, "v");
		for (final var column : view.getColumns()) {
			verify(viewNames.get(column.getName()), column);
		}
		final Map<String, TypeColumn> columns = new LinkedHashMap<>();
		if (attributes == null) {
			final var type = read(dialect, connection, typeSchema).getTypes().get(addressName);
			assertNotNull(type);
			type.getColumns().forEach(column -> columns.put(column.getName(), column));
		} else {
			final var reader = attributes.apply(dialect);
			reader.setReaderOptions(new ReaderOptions());
			reader.setSchemaName(typeSchema);
			reader.getAllFull(connection).forEach(column -> columns.put(column.getName(), column));
		}
		assertEquals(4, columns.size());
		final Map<String, String> attributeNames = serverNames(connection, typeSchema, addressName);
		for (final String name : new String[] { "mood", "code", "moods" }) {
			verify(attributeNames.get(name), columns.get(name));
		}
	}

	private static void verify(final String expected, final AbstractColumn<?> column) {
		assertNotNull(expected);
		System.out.println("named type column " + column.getName() + ": " + column.getDataTypeName());
		// The shared model upper-cases a type name in backquotes. dolphin folds the
		// name back to lower case, so only the case differs.
		final boolean backquoted = expected.startsWith("`");
		assertEquals(backquoted ? expected.toUpperCase(Locale.ROOT) : expected,
				backquoted ? column.getDataTypeName().toUpperCase(Locale.ROOT) : column.getDataTypeName(),
				column.getName());
	}

	/** Names from format_type, which qualifies them because no type schema is on the search path. */
	private static Map<String, String> serverNames(final Connection connection, final String schema,
			final String relation) throws SQLException {
		final Map<String, String> result = new LinkedHashMap<>();
		try (var statement = connection.prepareStatement(
				"SELECT a.attname, format_type(a.atttypid, null) FROM pg_catalog.pg_attribute a"
						+ " JOIN pg_catalog.pg_class c ON a.attrelid = c.oid"
						+ " JOIN pg_catalog.pg_namespace n ON c.relnamespace = n.oid"
						+ " WHERE a.attnum > 0 AND n.nspname = ? AND c.relname = ?")) {
			statement.setString(1, schema);
			statement.setString(2, relation);
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					result.put(rows.getString(1), rows.getString(2).replace("[]", ""));
				}
			}
		}
		return result;
	}

	private static Schema read(final Dialect dialect, final Connection connection,
			final String name) {
		final var reader = dialect.getCatalogReader().getSchemaReader();
		reader.setSchemaName(name);
		return reader.getAllFull(connection).stream().filter(s -> name.equals(s.getName())).findFirst().orElseThrow();
	}
}
