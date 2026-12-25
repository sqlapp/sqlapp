/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.edb.oracle.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.model.PostgresMigrationModelExecutor;
import dev.sqlapp.data.db.dialect.postgres.model.PostgresModelConnections;
import dev.sqlapp.data.schemas.migration.MigrationModel;

/**
 * Experimental EDB Postgres Advanced Server 14–18 Transform, using the shared
 * PostgreSQL transaction path (transactional DDL, advisory output locks,
 * {@code lock_timeout}, TRUNCATE or DELETE replacement and native transaction
 * status lookup).
 * <ul>
 * <li>Ownership markers carry their own prefix, so outputs of the PostgreSQL
 * executor are never taken over, and the reverse.</li>
 * <li>The PostgreSQL JDBC driver is required; EDB's own driver is not
 * qualified.</li>
 * <li>{@code edb_stmt_level_tx = on} is refused: statement-level rollback
 * changes how a failed statement leaves the run transaction, and the shared
 * path is verified only with PostgreSQL transaction semantics.</li>
 * <li>With {@code edb_redwood_date = on}, EPAS creates a declared DATE column
 * as TIMESTAMP(0), so the table would never match its declaration. Declared
 * DATE columns are then refused; declare TIMESTAMP(0), which is what EPAS
 * stores.</li>
 * <li>Structural rebuilds and tree steps stay disabled until they are verified
 * on EPAS.</li>
 * </ul>
 */
public final class EdbOracleMigrationModelExecutor extends PostgresMigrationModelExecutor {
	static final String SETTINGS_SQL = "SELECT pg_catalog.current_setting('edb_stmt_level_tx', true),"
			+ " pg_catalog.current_setting('edb_redwood_date', true)";

	private boolean redwoodDate;

	public EdbOracleMigrationModelExecutor(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected String managementMarkerPrefix() {
		return "sqlapp-edb-oracle-transform:1";
	}

	@Override
	protected void validateExecutionConnection(Connection connection) throws SQLException {
		PostgresModelConnections.requirePgJdbc(connection, dialect.getProductName());
		try (var statement = connection.createStatement(); var rows = statement.executeQuery(SETTINGS_SQL)) {
			if (!rows.next())
				throw new SQLException("Cannot read the EDB Postgres Advanced Server Transform settings");
			if (on(rows.getString(1), "edb_stmt_level_tx"))
				throw new IllegalArgumentException(
						"EDB Postgres Advanced Server Transform requires edb_stmt_level_tx = off;"
								+ " statement-level rollback is not verified with the shared transaction path."
								+ " Set it off for the Transform session or role");
			redwoodDate = on(rows.getString(2), "edb_redwood_date");
		}
	}

	/** A missing parameter is the PostgreSQL behavior, that is off. */
	private static boolean on(String value, String parameter) throws SQLException {
		if (value == null || "off".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value))
			return false;
		if ("on".equalsIgnoreCase(value) || "true".equalsIgnoreCase(value))
			return true;
		throw new SQLException("Cannot interpret EDB Postgres Advanced Server setting " + parameter);
	}

	@Override
	public void validateModels(Connection connection, List<MigrationModel> models) throws SQLException {
		super.validateModels(connection, models);
		if (!redwoodDate)
			return;
		var dates = models.stream().flatMap(model -> model.columns().stream()
				.filter(column -> column.dataType() == DataType.DATE).map(column -> model.name() + "." + column.name()))
				.toList();
		if (!dates.isEmpty())
			throw new IllegalArgumentException("EDB Postgres Advanced Server creates DATE columns as TIMESTAMP(0) while"
					+ " edb_redwood_date = on, so the declared columns " + dates + " would never match their table."
					+ " Declare them as TIMESTAMP(0), or set edb_redwood_date off for the Transform session");
	}
}
