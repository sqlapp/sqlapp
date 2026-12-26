/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.purge;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.purge.MySqlRowPurgeSupport;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeBatchStrategy;

/**
 * Row purge on MariaDB 10.5 and later, as on MySQL:
 * {@code DELETE FROM db.t WHERE <predicate> LIMIT ?} on InnoDB tables, with the
 * same check of the binary log format. Differences:
 * <ul>
 * <li>An index is usable unless it is ignored ({@code STATISTICS.IGNORED},
 * MariaDB 10.6 and later); MariaDB has no invisible indexes.</li>
 * <li>System-versioned tables ({@code TABLE_TYPE = 'SYSTEM VERSIONED'}) and
 * sequences are {@code UNSUPPORTED}, as every table type but
 * {@code BASE TABLE}.</li>
 * <li>A statement timeout of {@code max_statement_time} (error 1969) is a
 * statement timeout.</li>
 * </ul>
 * {@code skipLocked} is not supported.
 */
public class MariadbRowPurgeSupport extends MySqlRowPurgeSupport {

	/** The batch strategy of MariaDB. */
	public static final RowPurgeBatchStrategy STRATEGY = new RowPurgeBatchStrategy("mariadb-delete-limit",
			RowPurgeBatchStrategy.Identity.NATIVE_LIMIT, false, true);

	/** {@code ER_STATEMENT_TIMEOUT}: {@code max_statement_time} exceeded. */
	private static final int ER_STATEMENT_TIMEOUT = 1969;

	public MariadbRowPurgeSupport(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected String productLabel() {
		return "MariaDB";
	}

	@Override
	public RowPurgeBatchStrategy strategy() {
		return STRATEGY;
	}

	/**
	 * {@code IGNORED} exists from MariaDB 10.6; before it every index is used.
	 */
	@Override
	protected String indexVisibleExpression(Connection connection) throws SQLException {
		DatabaseMetaData meta = connection.getMetaData();
		int major = meta.getDatabaseMajorVersion();
		int minor = meta.getDatabaseMinorVersion();
		boolean ignored = major > 10 || major == 10 && minor >= 6;
		return ignored ? "CASE WHEN IGNORED = 'YES' THEN 'NO' ELSE 'YES' END" : "'YES'";
	}

	@Override
	public FailureKind classify(SQLException e) {
		if (e.getErrorCode() == ER_STATEMENT_TIMEOUT) {
			return FailureKind.STATEMENT_TIMEOUT;
		}
		return super.classify(e);
	}
}
