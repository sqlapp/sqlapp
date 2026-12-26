/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.purge;

import java.sql.Connection;
import java.sql.SQLException;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.purge.PostgresRowPurgeSupport;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Row purge on openGauss, checked on 5.0, 6.0 and 7.0. The batches are those of
 * PostgreSQL: rows are selected and locked with {@code FOR UPDATE [SKIP LOCKED]}
 * and deleted by {@code ctid}, or by {@code tableoid} and {@code ctid} on a
 * partitioned table, whose {@code tableoid} is the partition. The differences
 * from PostgreSQL are in the catalog and the settings:
 * <ul>
 * <li>A partitioned table has {@code relkind = 'r'} and {@code parttype}
 * {@code 'p'}, or {@code 's'} with subpartitions. Value partitioned tables
 * ({@code 'v'}) are not supported.</li>
 * <li>There is no {@code ROWS FROM} and no {@code pg_index.indislive}, so the
 * catalog queries join the requested tables through {@code unnest} in a
 * subquery, and a range index is a valid and ready {@code btree}, or
 * {@code ubtree} on an Ustore table.</li>
 * <li>A wait for a row lock ends after {@code update_lockwait_timeout} and a
 * wait for another lock after {@code lockwait_timeout}, both with
 * {@code YY003}; see {@link OpenGaussMaintenanceSessionSupport}.</li>
 * </ul>
 */
public class OpenGaussRowPurgeSupport extends PostgresRowPurgeSupport {

	/** The SQLSTATE of a lock wait that reached its timeout. */
	static final String LOCK_WAIT_TIMEOUT = "YY003";

	public OpenGaussRowPurgeSupport(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected String targets() {
		return "JOIN (SELECT pg_catalog.unnest(?::text[]) AS s, pg_catalog.unnest(?::text[]) AS t) AS w "
				+ "ON n.nspname = w.s AND c.relname = w.t ";
	}

	/** {@code 'p'} for a partitioned table, {@code 'x'} for a value partitioned one. */
	@Override
	protected String relkindColumn() {
		return "CASE WHEN c.relkind <> 'r' OR c.parttype = 'n' THEN c.relkind::text "
				+ "WHEN c.parttype IN ('p', 's') THEN 'p' ELSE 'x' END";
	}

	@Override
	protected String rangeIndexCondition() {
		return "a.amname IN ('btree', 'ubtree') AND x.indisvalid AND x.indisready";
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return new OpenGaussMaintenanceSessionSupport().resolveTable(connection, schemaName, tableName);
	}

	@Override
	public FailureKind classify(SQLException e) {
		return LOCK_WAIT_TIMEOUT.equals(e.getSQLState()) ? FailureKind.LOCK_TIMEOUT : super.classify(e);
	}
}
