/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * Runs the PostgreSQL catalog queries of the metadata readers in an openGauss
 * {@code B} database, where the {@code dolphin} extension reads SQL as MySQL
 * does.
 * <p>
 * The SQL differs there. {@code "name"} is a string, so double-quoted
 * identifiers are written with backquotes, and {@code quote_ident} and
 * {@code format}, which dolphin replaces with the MySQL {@code FORMAT}, are
 * called as {@code pg_catalog.format('%I', ...)}, which quotes with backquotes.
 * The rewriting applies to the catalog queries sqlapp writes, which never use
 * {@code #}: dolphin reads it as a comment.
 * </p>
 * <p>
 * Two session settings are changed for the query and put back afterwards.
 * {@code ||} is a logical OR, so {@code pipes_as_concat} is added to
 * {@code dolphin.sql_mode}; {@code ansi_quotes} is not, because the server
 * would then write view and constraint definitions with double quotes, which a
 * B session cannot run. And dolphin writes booleans as {@code 1} and {@code 0}
 * for every client except {@code gsql}; then {@code pg_get_expr} and the other
 * functions that write definitions turn a {@code true} constant into
 * {@code false} (measured on openGauss 7.0.0-RC3). So {@code application_name}
 * is {@code gsql} while the catalog is read. {@code getBoolean} of the result
 * sets also reads {@code 1} as true.
 * </p>
 */
public final class DolphinMetadataConnection {
	/** The dolphin setting that holds the MySQL SQL modes. */
	static final String SQL_MODE = "dolphin.sql_mode";
	/** The SQL mode that makes {@code ||} concatenate. */
	static final String PIPES_AS_CONCAT = "pipes_as_concat";
	/** The setting whose value {@code gsql} makes dolphin write booleans as PostgreSQL does. */
	static final String APPLICATION_NAME = "application_name";
	/** The client name for which dolphin writes {@code t} and {@code f}. */
	static final String GSQL = "gsql";

	private DolphinMetadataConnection() {
	}

	/**
	 * Runs a catalog query on a connection to a B database.
	 *
	 * @param connection the connection the reader was given
	 * @param query      the query
	 * @return the result of the query
	 */
	public static <T> T run(final Connection connection, final Function<Connection, T> query) {
		if (Proxy.isProxyClass(connection.getClass())
				&& Proxy.getInvocationHandler(connection) instanceof Rewriting) {
			return query.apply(connection);
		}
		final String[] previous;
		try {
			previous = settings(connection);
			final String modes = hasMode(previous[0], PIPES_AS_CONCAT) ? previous[0]
					: previous[0].isEmpty() ? PIPES_AS_CONCAT : previous[0] + "," + PIPES_AS_CONCAT;
			if (modes.equals(previous[0]) && GSQL.equals(previous[1])) {
				return query.apply(wrap(connection));
			}
			set(connection, modes, GSQL);
		} catch (final SQLException e) {
			throw new IllegalStateException("Cannot set " + SQL_MODE + " and " + APPLICATION_NAME
					+ " for reading openGauss B metadata", e);
		}
		final T result;
		try {
			result = query.apply(wrap(connection));
		} catch (final RuntimeException | Error e) {
			try {
				set(connection, previous[0], previous[1]);
			} catch (final SQLException | RuntimeException restore) {
				e.addSuppressed(restore);
			}
			throw e;
		}
		try {
			set(connection, previous[0], previous[1]);
		} catch (final SQLException e) {
			throw new IllegalStateException(SQL_MODE + " and " + APPLICATION_NAME + " cannot be put back to "
					+ previous[0] + " and " + previous[1], e);
		}
		return result;
	}

	/** The SQL mode that makes {@code "name"} an identifier. */
	static final String ANSI_QUOTES = "ansi_quotes";

	/**
	 * The JDBC metadata of a connection to a B database. The driver's metadata
	 * queries quote their column aliases with double quotes and concatenate with
	 * {@code ||}, so each call that returns a result set runs with
	 * {@code ansi_quotes} and {@code pipes_as_concat} added to
	 * {@code dolphin.sql_mode} and {@code application_name} set to
	 * {@code gsql}; the settings are put back when it returns. The driver reads
	 * the whole result before it returns. The driver's query for
	 * {@code getImportedKeys}, {@code getExportedKeys} and
	 * {@code getCrossReference} uses a name that dolphin reserves (measured on
	 * openGauss 7.0.0-RC3), so these read {@code pg_constraint} with
	 * {@link #FOREIGN_KEYS} instead and return the same columns.
	 *
	 * @param connection a connection to a B database
	 * @return its metadata
	 * @throws SQLException when the driver gives no metadata
	 */
	public static DatabaseMetaData metaData(final Connection connection) throws SQLException {
		final DatabaseMetaData metaData = connection.getMetaData();
		return (DatabaseMetaData) Proxy.newProxyInstance(DolphinMetadataConnection.class.getClassLoader(),
				new Class<?>[] { DatabaseMetaData.class }, (proxy, method, args) -> {
					if (method.getReturnType() != ResultSet.class) {
						try {
							return method.invoke(metaData, args);
						} catch (final InvocationTargetException e) {
							throw e.getCause();
						}
					}
					final String[] previous = settings(connection);
					String modes = previous[0];
					for (final String mode : new String[] { ANSI_QUOTES, PIPES_AS_CONCAT }) {
						if (!hasMode(modes, mode)) {
							modes = modes.isEmpty() ? mode : modes + "," + mode;
						}
					}
					final boolean change = !modes.equals(previous[0]) || !GSQL.equals(previous[1]);
					if (change) {
						set(connection, modes, GSQL);
					}
					Throwable failure = null;
					try {
						final Object rows = FOREIGN_KEY_METHODS.contains(method.getName())
								? foreignKeys(connection, method.getName(), args)
								: method.invoke(metaData, args);
						return rows == null ? null
								: Proxy.newProxyInstance(DolphinMetadataConnection.class.getClassLoader(),
										new Class<?>[] { ResultSet.class }, new Rewriting(rows, connection));
					} catch (final InvocationTargetException e) {
						failure = e.getCause();
						throw failure;
					} finally {
						if (change) {
							try {
								set(connection, previous[0], previous[1]);
							} catch (final SQLException | RuntimeException restore) {
								if (failure == null) {
									throw restore;
								}
								failure.addSuppressed(restore);
							}
						}
					}
				});
	}

	private static final java.util.Set<String> FOREIGN_KEY_METHODS = java.util.Set.of("getImportedKeys",
			"getExportedKeys", "getCrossReference");

	/**
	 * The columns of {@link DatabaseMetaData#getImportedKeys}, read from
	 * {@code pg_constraint} as the PostgreSQL driver does; the parameters are the
	 * schema and table of the referenced and of the referencing table, each
	 * twice, where null matches any.
	 */
	static final String FOREIGN_KEYS = """
			SELECT NULL::text AS "PKTABLE_CAT", pkn.nspname AS "PKTABLE_SCHEM", pkc.relname AS "PKTABLE_NAME",
			pka.attname AS "PKCOLUMN_NAME", NULL::text AS "FKTABLE_CAT", fkn.nspname AS "FKTABLE_SCHEM",
			fkc.relname AS "FKTABLE_NAME", fka.attname AS "FKCOLUMN_NAME", k.n::int2 AS "KEY_SEQ",
			(CASE con.confupdtype WHEN 'c' THEN 0 WHEN 'n' THEN 2 WHEN 'd' THEN 4 WHEN 'r' THEN 1 ELSE 3 END)::int2
			    AS "UPDATE_RULE",
			(CASE con.confdeltype WHEN 'c' THEN 0 WHEN 'n' THEN 2 WHEN 'd' THEN 4 WHEN 'r' THEN 1 ELSE 3 END)::int2
			    AS "DELETE_RULE",
			con.conname AS "FK_NAME", pki.relname AS "PK_NAME",
			(CASE WHEN con.condeferrable THEN CASE WHEN con.condeferred THEN 5 ELSE 6 END ELSE 7 END)::int2
			    AS "DEFERRABILITY"
			FROM pg_catalog.pg_constraint con
			JOIN pg_catalog.generate_series(1, 32) AS k(n) ON k.n <= pg_catalog.array_length(con.conkey, 1)
			JOIN pg_catalog.pg_class fkc ON fkc.oid = con.conrelid
			JOIN pg_catalog.pg_namespace fkn ON fkn.oid = fkc.relnamespace
			JOIN pg_catalog.pg_attribute fka ON fka.attrelid = con.conrelid AND fka.attnum = con.conkey[k.n]
			JOIN pg_catalog.pg_class pkc ON pkc.oid = con.confrelid
			JOIN pg_catalog.pg_namespace pkn ON pkn.oid = pkc.relnamespace
			JOIN pg_catalog.pg_attribute pka ON pka.attrelid = con.confrelid AND pka.attnum = con.confkey[k.n]
			LEFT JOIN pg_catalog.pg_class pki ON pki.oid = con.conindid
			WHERE con.contype = 'f'
			AND (CAST(? AS text) IS NULL OR pkn.nspname = ?) AND (CAST(? AS text) IS NULL OR pkc.relname = ?)
			AND (CAST(? AS text) IS NULL OR fkn.nspname = ?) AND (CAST(? AS text) IS NULL OR fkc.relname = ?)
			""";

	private static ResultSet foreignKeys(final Connection connection, final String method, final Object[] args)
			throws SQLException {
		final String pkSchema, pkTable, fkSchema, fkTable, order;
		switch (method) {
		case "getImportedKeys" -> {
			pkSchema = null;
			pkTable = null;
			fkSchema = (String) args[1];
			fkTable = (String) args[2];
			order = "\"PKTABLE_SCHEM\", \"PKTABLE_NAME\", \"KEY_SEQ\"";
		}
		case "getExportedKeys" -> {
			pkSchema = (String) args[1];
			pkTable = (String) args[2];
			fkSchema = null;
			fkTable = null;
			order = "\"FKTABLE_SCHEM\", \"FKTABLE_NAME\", \"KEY_SEQ\"";
		}
		default -> {
			pkSchema = (String) args[1];
			pkTable = (String) args[2];
			fkSchema = (String) args[4];
			fkTable = (String) args[5];
			order = "\"FKTABLE_SCHEM\", \"FKTABLE_NAME\", \"KEY_SEQ\"";
		}
		}
		final PreparedStatement statement = connection.prepareStatement(FOREIGN_KEYS + "ORDER BY " + order);
		try {
			int index = 1;
			for (final String value : new String[] { pkSchema, pkTable, fkSchema, fkTable }) {
				statement.setString(index++, value);
				statement.setString(index++, value);
			}
			statement.closeOnCompletion();
			return statement.executeQuery();
		} catch (final SQLException | RuntimeException e) {
			statement.close();
			throw e;
		}
	}

	/**
	 * A connection for the PostgreSQL SQL of a component that runs other SQL on
	 * the same connection between its own statements, such as the Transform
	 * executor between the model queries of the user. Each statement it creates
	 * is rewritten with {@link #rewrite(String)} and runs with
	 * {@code pipes_as_concat} added to {@code dolphin.sql_mode} and
	 * {@code application_name} set to {@code gsql}; both are put back after the
	 * statement, so other SQL on the connection runs with the caller's settings.
	 * Its result sets read {@code 1} as true. A setting changed inside a
	 * transaction that rolls back returns to its value at the start of the
	 * transaction, which is the caller's.
	 *
	 * @param connection a connection to a B database
	 * @return the connection for PostgreSQL SQL
	 */
	public static Connection session(final Connection connection) {
		if (Proxy.isProxyClass(connection.getClass()) && Proxy.getInvocationHandler(connection) instanceof Session) {
			return connection;
		}
		final Session handler = new Session(connection, new SessionSettings(connection), null);
		final Connection proxy = (Connection) Proxy.newProxyInstance(DolphinMetadataConnection.class.getClassLoader(),
				new Class<?>[] { Connection.class }, handler);
		handler.root = proxy;
		return proxy;
	}

	/**
	 * @param connection a connection, perhaps from {@link #session(Connection)}
	 * @return the connection that {@link #session(Connection)} was given, or the
	 *         connection itself
	 */
	public static Connection unwrapSession(final Connection connection) {
		if (Proxy.isProxyClass(connection.getClass())
				&& Proxy.getInvocationHandler(connection) instanceof Session session) {
			return (Connection) session.target;
		}
		return connection;
	}

	/** The settings of a {@link #session(Connection)} statement and the caller's. */
	private static final class SessionSettings {
		private final Connection connection;
		private String[] caller;
		private String modes;

		SessionSettings(final Connection connection) {
			this.connection = connection;
		}

		Object run(final Method method, final Object target, final Object[] args) throws Throwable {
			if (caller == null) {
				caller = settings(connection);
				modes = hasMode(caller[0], PIPES_AS_CONCAT) ? caller[0]
						: caller[0].isEmpty() ? PIPES_AS_CONCAT : caller[0] + "," + PIPES_AS_CONCAT;
			}
			final boolean change = !modes.equals(caller[0]) || !GSQL.equals(caller[1]);
			if (change) {
				set(connection, modes, GSQL);
			}
			Throwable failure = null;
			try {
				return method.invoke(target, args);
			} catch (final InvocationTargetException e) {
				failure = e.getCause();
				throw failure;
			} finally {
				if (change) {
					try {
						set(connection, caller[0], caller[1]);
					} catch (final SQLException | RuntimeException restore) {
						if (failure == null) {
							throw restore;
						}
						failure.addSuppressed(restore);
					}
				}
			}
		}
	}

	private static final class Session implements InvocationHandler {
		private final Object target;
		private final SessionSettings settings;
		private Connection root;

		Session(final Object target, final SessionSettings settings, final Connection root) {
			this.target = target;
			this.settings = settings;
			this.root = root;
		}

		@Override
		public Object invoke(final Object proxy, final Method method, final Object[] args) throws Throwable {
			final String name = method.getName();
			final Object[] actual = args == null ? null : args.clone();
			if (actual != null && actual.length > 0 && actual[0] instanceof String sql
					&& (name.startsWith("prepare") || name.startsWith("execute") || "addBatch".equals(name)
							|| "nativeSQL".equals(name))) {
				actual[0] = rewrite(sql);
			}
			if ("getConnection".equals(name) && (actual == null || actual.length == 0) && !(target instanceof Connection)) {
				return root;
			}
			final Object result;
			if (name.startsWith("execute") && target instanceof Statement) {
				result = settings.run(method, target, actual);
			} else {
				try {
					result = method.invoke(target, actual);
				} catch (final InvocationTargetException e) {
					throw e.getCause();
				}
			}
			final Class<?> type = method.getReturnType();
			if (result == null) {
				return null;
			}
			if (type == Statement.class || type == PreparedStatement.class || type == java.sql.CallableStatement.class) {
				return Proxy.newProxyInstance(DolphinMetadataConnection.class.getClassLoader(), new Class<?>[] { type },
						new Session(result, settings, root));
			}
			if (type == ResultSet.class) {
				return Proxy.newProxyInstance(DolphinMetadataConnection.class.getClassLoader(),
						new Class<?>[] { ResultSet.class }, new Rewriting(result, root));
			}
			return result;
		}
	}

	/** An action on a connection. */
	@FunctionalInterface
	public interface SqlAction {
		void run() throws SQLException;
	}

	/**
	 * Runs an action with {@code application_name} set to {@code gsql} and SQL
	 * modes added to {@code dolphin.sql_mode}, and puts both back afterwards.
	 * <p>
	 * Statements that create tables need the client name: in another session,
	 * {@code CREATE TABLE ... AS SELECT true} stores {@code false} for a boolean
	 * constant (openGauss 7.0.0-RC3), while {@code INSERT ... SELECT} and
	 * computed booleans are stored correctly. The client name changes how
	 * booleans are written to the client, not what the SQL means.
	 * </p>
	 *
	 * @param connection a connection to a B database
	 * @param modes      the modes to add, such as {@code ansi_quotes}; may be empty
	 * @param action     the action
	 * @throws SQLException when the action or a setting fails
	 */
	public static void withDolphinSession(final Connection connection, final List<String> modes,
			final SqlAction action) throws SQLException {
		final String[] previous = settings(connection);
		String changed = previous[0];
		for (final String mode : modes) {
			if (!hasMode(changed, mode)) {
				changed = changed.isEmpty() ? mode : changed + "," + mode;
			}
		}
		if (changed.equals(previous[0]) && GSQL.equals(previous[1])) {
			action.run();
			return;
		}
		set(connection, changed, GSQL);
		try {
			action.run();
		} catch (final SQLException | RuntimeException | Error e) {
			try {
				set(connection, previous[0], previous[1]);
			} catch (final SQLException | RuntimeException restore) {
				e.addSuppressed(restore);
			}
			throw e;
		}
		set(connection, previous[0], previous[1]);
	}

	static boolean hasMode(final String modes, final String mode) {
		for (final String each : modes.split(",")) {
			if (each.trim().equalsIgnoreCase(mode)) {
				return true;
			}
		}
		return false;
	}

	private static String[] settings(final Connection connection) throws SQLException {
		try (Statement statement = connection.createStatement();
				ResultSet rows = statement.executeQuery("SELECT pg_catalog.current_setting('" + SQL_MODE
						+ "'), pg_catalog.current_setting('" + APPLICATION_NAME + "')")) {
			if (!rows.next()) {
				throw new SQLException("No value of " + SQL_MODE);
			}
			return new String[] { nullToEmpty(rows.getString(1)), nullToEmpty(rows.getString(2)) };
		}
	}

	private static String nullToEmpty(final String value) {
		return value == null ? "" : value;
	}

	private static void set(final Connection connection, final String modes, final String application)
			throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT pg_catalog.set_config('" + SQL_MODE
				+ "', ?, false), pg_catalog.set_config('" + APPLICATION_NAME + "', ?, false)")) {
			statement.setString(1, modes);
			statement.setString(2, application);
			try (ResultSet rows = statement.executeQuery()) {
				rows.next();
			}
		}
	}

	/**
	 * @param connection a connection to a B database
	 * @return a connection that rewrites the SQL of its statements with
	 *         {@link #rewrite(String)}; the statements and result sets it gives
	 *         return it as their connection
	 */
	static Connection wrap(final Connection connection) {
		final Rewriting handler = new Rewriting(connection, null);
		final Connection proxy = (Connection) Proxy.newProxyInstance(DolphinMetadataConnection.class.getClassLoader(),
				new Class<?>[] { Connection.class }, handler);
		handler.root = proxy;
		return proxy;
	}

	/**
	 * Rewrites a PostgreSQL catalog query for dolphin: double-quoted identifiers
	 * become backquoted, and {@code quote_ident(x)} and {@code format(...)} call
	 * {@code pg_catalog.format}. String literals and comments are kept.
	 *
	 * @param sql the query
	 * @return the query for a B database
	 */
	public static String rewrite(final String sql) {
		if (sql == null) {
			return null;
		}
		final StringBuilder out = new StringBuilder(sql.length() + 16);
		final int length = sql.length();
		int i = 0;
		while (i < length) {
			final char c = sql.charAt(i);
			if (c == '\'') {
				final int end = literalEnd(sql, i);
				out.append(sql, i, end);
				i = end;
			} else if (c == '-' && i + 1 < length && sql.charAt(i + 1) == '-') {
				final int end = sql.indexOf('\n', i);
				final int stop = end < 0 ? length : end;
				out.append(sql, i, stop);
				i = stop;
			} else if (c == '/' && i + 1 < length && sql.charAt(i + 1) == '*') {
				final int end = sql.indexOf("*/", i + 2);
				final int stop = end < 0 ? length : end + 2;
				out.append(sql, i, stop);
				i = stop;
			} else if (c == '"') {
				final StringBuilder name = new StringBuilder();
				int j = i + 1;
				while (j < length) {
					final char d = sql.charAt(j);
					if (d == '"') {
						if (j + 1 < length && sql.charAt(j + 1) == '"') {
							name.append('"');
							j += 2;
							continue;
						}
						break;
					}
					name.append(d);
					j++;
				}
				out.append('`').append(name.toString().replace("`", "``")).append('`');
				i = Math.min(j + 1, length);
			} else if (c == '`') {
				final int end = sql.indexOf('`', i + 1);
				final int stop = end < 0 ? length : end + 1;
				out.append(sql, i, stop);
				i = stop;
			} else if (Character.isLetter(c) || c == '_') {
				int j = i + 1;
				while (j < length && (Character.isLetterOrDigit(sql.charAt(j)) || sql.charAt(j) == '_'
						|| sql.charAt(j) == '$')) {
					j++;
				}
				final String word = sql.substring(i, j);
				final String lower = word.toLowerCase(Locale.ROOT);
				int k = j;
				while (k < length && Character.isWhitespace(sql.charAt(k))) {
					k++;
				}
				final boolean call = k < length && sql.charAt(k) == '(';
				final boolean qualified = endsWithQualifier(out);
				if (call && "quote_ident".equals(lower)) {
					out.append(qualified ? "format('%I', " : "pg_catalog.format('%I', ");
					i = k + 1;
				} else if (call && "format".equals(lower) && !qualified) {
					out.append("pg_catalog.format");
					i = j;
				} else {
					out.append(word);
					i = j;
				}
			} else {
				out.append(c);
				i++;
			}
		}
		return out.toString();
	}

	private static boolean endsWithQualifier(final StringBuilder out) {
		int i = out.length() - 1;
		while (i >= 0 && Character.isWhitespace(out.charAt(i))) {
			i--;
		}
		return i >= 0 && out.charAt(i) == '.';
	}

	/** The end of a literal: dolphin reads both {@code ''} and a backslash as escapes. */
	private static int literalEnd(final String sql, final int start) {
		int i = start + 1;
		while (i < sql.length()) {
			final char c = sql.charAt(i);
			if (c == '\\') {
				i += 2;
				continue;
			}
			if (c == '\'') {
				if (i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
					i += 2;
					continue;
				}
				return i + 1;
			}
			i++;
		}
		return sql.length();
	}

	private static final class Rewriting implements InvocationHandler {
		private static final java.util.Set<Class<?>> WRAPPED = java.util.Set.of(Statement.class,
				PreparedStatement.class, java.sql.CallableStatement.class, ResultSet.class);

		private final Object target;
		private Connection root;

		Rewriting(final Object target, final Connection root) {
			this.target = target;
			this.root = root;
		}

		@Override
		public Object invoke(final Object proxy, final Method method, final Object[] args) throws Throwable {
			final String name = method.getName();
			final Object[] actual = args == null ? null : args.clone();
			if (actual != null && actual.length > 0 && actual[0] instanceof String sql
					&& (name.startsWith("prepare") || name.startsWith("execute") || "addBatch".equals(name)
							|| "nativeSQL".equals(name))) {
				actual[0] = rewrite(sql);
			}
			if ("getConnection".equals(name) && (actual == null || actual.length == 0)) {
				return root;
			}
			if ("getBoolean".equals(name) && target instanceof ResultSet rows && actual != null && actual.length == 1) {
				// dolphin sends booleans as 1 and 0, which the driver reads as false.
				final String text = actual[0] instanceof Integer index ? rows.getString(index)
						: rows.getString((String) actual[0]);
				return text != null && ("1".equals(text) || "t".equalsIgnoreCase(text) || "true".equalsIgnoreCase(text));
			}
			final Object result;
			try {
				result = method.invoke(target, actual);
			} catch (final InvocationTargetException e) {
				throw e.getCause();
			}
			final Class<?> type = method.getReturnType();
			if (result != null && WRAPPED.contains(type)) {
				return Proxy.newProxyInstance(DolphinMetadataConnection.class.getClassLoader(), new Class<?>[] { type },
						new Rewriting(result, root));
			}
			return result;
		}
	}
}
