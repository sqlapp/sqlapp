/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlite.metadata;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * JDBC metadata of SQLite with the schema {@code main}. The driver reports no
 * schema, while sqlapp models the database file as the schema {@code main}, so a
 * table would not be found by its schema and name. Attached databases are not
 * reported, because the driver does not show which database a table is in.
 * <p>
 * Columns of a primary key are reported as NOT NULL. The driver reports the
 * declaration, and an {@code INTEGER PRIMARY KEY} is never NULL without one.
 * Primary keys are read with {@code pragma_table_info}, because the driver parses
 * the DDL and does not find the column of {@code PRIMARY KEY (ID ASC)}.
 * </p>
 */
public final class SqliteJdbcMetaData {
	private static final String SCHEMA = "main";

	private SqliteJdbcMetaData() {
	}

	public static DatabaseMetaData wrap(final DatabaseMetaData metadata) {
		return proxy(DatabaseMetaData.class, (proxy, method, args) -> {
			if ("getSchemas".equals(method.getName())) {
				return schemas(metadata, args == null ? null : (String) args[1]);
			}
			if ("supportsSchemasInTableDefinitions".equals(method.getName())) {
				return true;
			}
			if ("getPrimaryKeys".equals(method.getName()) && supportsPragmaFunctions(metadata)) {
				return primaryKeys(metadata, (String) args[2]);
			}
			final Object result = invoke(metadata, method, args);
			return result instanceof ResultSet rows ? rows(metadata, rows, "getColumns".equals(method.getName()))
					: result;
		});
	}

	private static ResultSet schemas(final DatabaseMetaData metadata, final String pattern) throws SQLException {
		return query(metadata, "SELECT '" + SCHEMA + "' AS TABLE_SCHEM, NULL AS TABLE_CATALOG WHERE '" + SCHEMA
				+ "' LIKE '" + (pattern == null ? "%" : pattern.replace("'", "''")) + "' ESCAPE '\\'");
	}

	/** Table-valued PRAGMA functions exist from SQLite 3.16. */
	private static boolean supportsPragmaFunctions(final DatabaseMetaData metadata) throws SQLException {
		final int major = metadata.getDatabaseMajorVersion();
		return major > 3 || major == 3 && metadata.getDatabaseMinorVersion() >= 16;
	}

	private static ResultSet primaryKeys(final DatabaseMetaData metadata, final String table) throws SQLException {
		final String name = "'" + table.replace("'", "''") + "'";
		return query(metadata, "SELECT NULL AS TABLE_CAT, '" + SCHEMA + "' AS TABLE_SCHEM, " + name
				+ " AS TABLE_NAME, name AS COLUMN_NAME, pk AS KEY_SEQ, NULL AS PK_NAME FROM pragma_table_info(" + name
				+ ", '" + SCHEMA + "') WHERE pk > 0 ORDER BY name");
	}

	private static ResultSet query(final DatabaseMetaData metadata, final String sql) throws SQLException {
		final Statement statement = metadata.getConnection().createStatement();
		try {
			statement.closeOnCompletion();
			return statement.executeQuery(sql);
		} catch (final SQLException e) {
			statement.close();
			throw e;
		}
	}

	private static ResultSet rows(final DatabaseMetaData metadata, final ResultSet rows, final boolean columns) {
		final Map<String, Set<String>> keys = new HashMap<>();
		return proxy(ResultSet.class, (proxy, method, args) -> {
			final Object result = invoke(rows, method, args);
			if (args == null || args.length != 1 || !(args[0] instanceof String label)) {
				return result;
			}
			if (result == null && label.toUpperCase(java.util.Locale.ROOT).endsWith("TABLE_SCHEM")) {
				return SCHEMA;
			}
			if (columns && "NULLABLE".equalsIgnoreCase(label) && "getInt".equals(method.getName())
					&& primaryKey(metadata, keys, rows.getString("TABLE_NAME")).contains(rows.getString("COLUMN_NAME"))) {
				return DatabaseMetaData.columnNoNulls;
			}
			return result;
		});
	}

	private static Set<String> primaryKey(final DatabaseMetaData metadata, final Map<String, Set<String>> keys,
			final String table) throws SQLException {
		Set<String> names = keys.get(table);
		if (names == null) {
			names = new HashSet<>();
			try (ResultSet rows = supportsPragmaFunctions(metadata) ? primaryKeys(metadata, table)
					: metadata.getPrimaryKeys(null, null, table)) {
				while (rows.next()) {
					names.add(rows.getString("COLUMN_NAME"));
				}
			}
			keys.put(table, names);
		}
		return names;
	}

	private static Object invoke(final Object target, final java.lang.reflect.Method method, final Object[] args)
			throws Throwable {
		try {
			return method.invoke(target, args);
		} catch (final InvocationTargetException e) {
			throw e.getCause();
		}
	}

	private static <T> T proxy(final Class<T> type, final InvocationHandler handler) {
		return type.cast(Proxy.newProxyInstance(SqliteJdbcMetaData.class.getClassLoader(), new Class<?>[] { type }, handler));
	}
}
