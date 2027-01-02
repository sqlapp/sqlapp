/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.zos.sql;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/**
 * Runs a utility operation that calls SYSPROC.DSNUTILU. The procedure reports a
 * failed utility only through its return code, which this class turns into an
 * exception. The caller owns the connection and its transaction.
 */
public final class Db2ZosUtilityExecutor {
	private static final int WARNING = 4;

	private final Dialect dialect;

	/**
	 * @param returnCode 0, or 4 for a completed utility with warnings
	 * @param output     the SYSPRINT lines of the utility
	 */
	public record Result(int returnCode, List<String> output) {
		public Result {
			output = List.copyOf(output);
		}
	}

	public Db2ZosUtilityExecutor(Dialect dialect) {
		this.dialect = Objects.requireNonNull(dialect, "dialect");
	}

	/** Gathers the statistics of a table with the default options. */
	public Result analyze(Connection connection, Table table) throws SQLException {
		return execute(connection,
				dialect.createSqlFactoryRegistry().createSqlRequired(table, SqlType.ANALYZE).getFirst());
	}

	/** Runs an operation of {@link Db2ZosAnalyzeTableFactory}. */
	public Result execute(Connection connection, SqlOperation operation) throws SQLException {
		Objects.requireNonNull(connection, "connection");
		String sql = Objects.requireNonNull(operation, "operation").getSqlText();
		if (sql == null || !sql.startsWith("CALL SYSPROC.DSNUTILU(") || !sql.endsWith(", ?)")) {
			throw new IllegalArgumentException("Expected a CALL of SYSPROC.DSNUTILU with an open return code.");
		}
		try (var statement = connection.prepareCall(sql)) {
			statement.registerOutParameter(1, Types.INTEGER);
			var output = new ArrayList<String>();
			for (boolean rows = statement.execute(); rows; rows = statement.getMoreResults()) {
				try (var result = statement.getResultSet()) {
					while (result.next()) {
						String line = result.getString(2);
						output.add(line == null ? "" : line.stripTrailing());
					}
				}
			}
			int returnCode = statement.getInt(1);
			if (statement.wasNull()) {
				throw new SQLException("The Db2 utility returned no return code.\n" + String.join("\n", output));
			}
			if (returnCode < 0 || returnCode > WARNING) {
				throw new SQLException("The Db2 utility failed with return code " + returnCode + ".\n"
						+ String.join("\n", output), null, returnCode);
			}
			return new Result(returnCode, output);
		}
	}
}
