/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.purge.PostgresRowPurgeSupport;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeBatchStrategy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlan;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeStatement;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableMetadata;

/**
 * Row purge on CockroachDB, checked on 24.3 and 25.4. It reads the metadata
 * through the PostgreSQL catalog that CockroachDB provides, with these
 * differences from PostgreSQL:
 * <ul>
 * <li>CockroachDB has no {@code ctid}. Its {@code DELETE} takes a row limit, so
 * a batch is {@code DELETE FROM s.t WHERE <predicate> LIMIT ?}. A batch that
 * waits for a row lock sees the committed row and deletes it only if it still
 * matches. No unique key is needed; {@code skipLocked} is not supported.</li>
 * <li>An index counts as a range index when it is a valid {@code prefix} index
 * whose first key column is not the hidden shard column of a hash-sharded
 * index ({@code crdb_internal_<column>_shard_<n>}). CockroachDB reports
 * {@code indisready} as false for every index, so it is not checked.
 * Inverted indexes are left out.</li>
 * <li>{@code lock_timeout} ends the wait for a row lock with {@code 55P03},
 * and {@code statement_timeout} cancels a batch with {@code 57014}, as on
 * PostgreSQL. A serialization failure ({@code 40001}) is retried like a
 * deadlock, up to {@code maxRetriesPerBatch}.</li>
 * <li>The run lock is kept in this JVM ({@link #isInJvmRunLock()}), because
 * the advisory locks of CockroachDB do not exclude other sessions; see
 * {@link CockroachMaintenanceSessionSupport}.</li>
 * <li>Every table is a regular table: the {@code PARTITION BY} of CockroachDB
 * places rows and does not make a partitioned table in the catalog.</li>
 * </ul>
 */
public class CockroachRowPurgeSupport extends PostgresRowPurgeSupport {

	/** The batch strategy: {@code DELETE ... LIMIT ?}. */
	public static final RowPurgeBatchStrategy LIMIT_STRATEGY = new RowPurgeBatchStrategy("cockroach-delete-limit",
			RowPurgeBatchStrategy.Identity.NATIVE_LIMIT, false, false);

	/** The prefix of the hidden shard column of a hash-sharded index. */
	static final String SHARD_COLUMN_PREFIX = "crdb\\_internal\\_%\\_shard\\_%";

	public CockroachRowPurgeSupport(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected String rangeIndexCondition() {
		return "a.amname = 'prefix' AND x.indisvalid AND x.indislive AND NOT EXISTS (SELECT 1 FROM "
				+ "pg_catalog.pg_attribute h WHERE h.attrelid = x.indrelid AND h.attnum = x.indkey[0] "
				+ "AND h.attname LIKE '" + SHARD_COLUMN_PREFIX + "')";
	}

	@Override
	protected RowPurgeTableMetadata.Kind kind(String relkind, boolean hasSubclass, List<RowPurgePlanIssue> issues) {
		return "r".equals(relkind) ? RowPurgeTableMetadata.Kind.REGULAR : RowPurgeTableMetadata.Kind.UNSUPPORTED;
	}

	@Override
	protected RowPurgeBatchStrategy strategy(RowPurgeTableMetadata.Kind kind, boolean hasSubclass) {
		return kind == RowPurgeTableMetadata.Kind.REGULAR ? LIMIT_STRATEGY : null;
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return new CockroachMaintenanceSessionSupport().resolveTable(connection, schemaName, tableName);
	}

	@Override
	public RowPurgeStatement deleteStatement(RowPurgePlan plan) {
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect()::quoteIdentifier);
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		return new RowPurgeStatement("DELETE FROM " + table(plan) + " WHERE " + predicate.sql() + " LIMIT ?",
				parameters);
	}

	/** Needs {@code SELECT} and {@code DELETE} on the table. */
	@Override
	public String permissionProblem(Connection connection, TableIdentity table) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(
				"SELECT pg_catalog.has_table_privilege(?::oid, 'SELECT'), pg_catalog.has_table_privilege(?::oid, 'DELETE')")) {
			statement.setLong(1, table.id());
			statement.setLong(2, table.id());
			try (ResultSet rs = statement.executeQuery()) {
				rs.next();
				List<String> missing = new ArrayList<>();
				if (!rs.getBoolean(1)) {
					missing.add("SELECT");
				}
				if (!rs.getBoolean(2)) {
					missing.add("DELETE");
				}
				return missing.isEmpty() ? null
						: "The user lacks " + String.join(", ", missing) + " on " + table.schemaName() + "."
								+ table.tableName();
			}
		}
	}

	@Override
	public boolean isInJvmRunLock() {
		return true;
	}
}
