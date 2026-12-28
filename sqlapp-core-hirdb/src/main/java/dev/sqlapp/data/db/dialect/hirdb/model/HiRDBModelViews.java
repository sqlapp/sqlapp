/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hirdb.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.View;
import dev.sqlapp.data.schemas.migration.MigrationModel;
import dev.sqlapp.jdbc.sql.SqlParser;
import dev.sqlapp.jdbc.transform.MigrationModelQuery;

/** Guarded view recreation: HiRDB DROP VIEW also drops dependent views and grants. */
final class HiRDBModelViews {
	/** Only object names and sqlapp status, safe for the shared Runner's reports. */
	static final class Failure extends SQLException {
		private static final long serialVersionUID = 1L;

		Failure(String message, Throwable cause) {
			super(message, cause);
		}
	}

	private final Dialect dialect;
	private final String schema;
	private final Map<String, String> definitions = new HashMap<>();
	private final Set<String> dependents = new HashSet<>();
	private final Set<String> grants = new HashSet<>();

	private HiRDBModelViews(Dialect dialect, String schema) {
		this.dialect = dialect;
		this.schema = schema;
	}

	static HiRDBModelViews read(Connection connection, Dialect dialect, String schema) throws SQLException {
		var catalog = new HiRDBModelViews(dialect, schema);
		// All views of the output schema in one query, including source fragments.
		try (var statement = connection.prepareStatement("SELECT VIEW_NAME,SOURCE_ORDER,VIEW_DEFINITION FROM MASTER.SQL_VIEWS"
				+ " WHERE VIEW_SCHEMA=? ORDER BY VIEW_NAME,SOURCE_ORDER")) {
			statement.setString(1, schema);
			var orders = new HashMap<String, Integer>();
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					String name = rows.getString(1);
					int expected = orders.getOrDefault(name, 0) + 1;
					String fragment = rows.getString(3);
					if (rows.getInt(2) != expected || fragment == null)
						throw new SQLException("Incomplete HiRDB view source: " + name);
					orders.put(name, expected);
					catalog.definitions.merge(name, fragment, String::concat);
				}
			}
		}
		// Do not restrict VIEW_SCHEMA: views in another schema can be deleted too.
		try (var statement = connection.prepareStatement("SELECT DISTINCT BASE_TABLE_NAME FROM MASTER.SQL_VIEW_TABLE_USAGE"
				+ " WHERE BASE_OWNER=? AND BASE_TYPE='V'")) {
			statement.setString(1, schema);
			try (var rows = statement.executeQuery()) {
				while (rows.next()) catalog.dependents.add(rows.getString(1));
			}
		}
		try (var statement = connection.prepareStatement("SELECT DISTINCT TABLE_NAME FROM MASTER.SQL_TABLE_PRIVILEGES"
				+ " WHERE TABLE_SCHEMA=? AND GRANTEE<>GRANTOR")) {
			statement.setString(1, schema);
			try (var rows = statement.executeQuery()) {
				while (rows.next()) catalog.grants.add(rows.getString(1));
			}
		}
		return catalog;
	}

	void build(Connection connection, MigrationModel model, String query, String marker,
			Function<String, String> quote) throws SQLException {
		String select;
		try (var evaluated = SqlParser.getInstance().parse(dialect, query).eval(new ParametersContext())) {
			if (!evaluated.getBindParameters().isEmpty())
				throw new IllegalArgumentException("HiRDB VIEW models cannot contain bind parameters: " + model.name());
			select = MigrationModelQuery.select(dialect, evaluated.getSql());
		} catch (java.io.IOException failure) {
			throw new SQLException("Could not close HiRDB view parameters", failure);
		}
		String name = dialect.unquote(model.name());
		String desired = createSql(name, select);
		String previous = definitions.get(name);
		if (previous != null && normalized(previous).equals(normalized(desired)))
			return;
		if (previous != null && (dependents.contains(name) || grants.contains(name)))
			throw new IllegalArgumentException("HiRDB cannot replace view " + model.name()
					+ " without dropping dependent views or explicit grants; nothing was changed");
		// CREATE validates the actual view grammar, not just SELECT metadata, before
		// the existing view is dropped. Probe cleanup must succeed before DROP.
		String probe = "SQLAPP_V_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
		statement(connection, createSql(probe, select));
		try {
			statement(connection, dropSql(probe));
		} catch (SQLException cleanup) {
			throw new Failure("HiRDB view probe cleanup failed; reconcile " + schema + "." + probe, cleanup);
		}
		if (previous != null)
			try {
				statement(connection, dropSql(name));
			} catch (SQLException drop) {
				throw new Failure("HiRDB view DROP failed; inspect " + schema + "." + name + " before retrying", drop);
			}
		boolean created = false;
		try {
			statement(connection, desired);
			created = true;
			comment(connection, name, marker, quote);
			definitions.put(name, desired);
		} catch (SQLException | RuntimeException failure) {
			try {
				if (created) statement(connection, dropSql(name));
				if (previous != null) {
					statement(connection, previous);
					comment(connection, name, marker, quote);
				}
			} catch (SQLException | RuntimeException restore) {
				failure.addSuppressed(restore);
				throw new Failure("HiRDB view replacement and restoration failed; reconcile "
						+ model.name() + " before continuing", failure);
			}
			throw failure;
		}
	}

	private String createSql(String name, String query) {
		var view = new View(name);
		view.setSchemaName(schema);
		view.setStatement(query);
		return sql(view, SqlType.CREATE);
	}

	private String dropSql(String name) {
		var view = new View(name);
		view.setSchemaName(schema);
		return sql(view, SqlType.DROP);
	}

	private String sql(View view, SqlType type) {
		var registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setForceQuoteNames(true);
		registry.getOptions().setCreateIfNotExists(false);
		List<dev.sqlapp.data.db.sql.SqlOperation> operations = registry.createSqlRequired(view, type);
		if (operations.size() != 1)
			throw new IllegalStateException("Expected one HiRDB view DDL statement");
		return operations.getFirst().getSqlText();
	}

	private void comment(Connection connection, String name, String marker, Function<String, String> quote) throws SQLException {
		// HiRDB uses COMMENT ON TABLE for both tables and views.
		statement(connection, "COMMENT ON TABLE " + quote.apply(schema) + "." + quote.apply(name)
				+ " IS " + dialect.toStringLiteral(marker));
	}

	private static String normalized(String sql) {
		return sql.strip().replaceFirst(";\\s*$", "").strip();
	}

	private static void statement(Connection connection, String sql) throws SQLException {
		try (var statement = connection.createStatement()) {
			statement.execute(sql);
		}
	}
}
