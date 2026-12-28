/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.phoenix.purge;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeBatchStrategy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlan;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeStatement;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableMetadata;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

/**
 * Row purge on Apache Phoenix 4.7 and later, from the documentation; not
 * verified against a server.
 * <p>
 * A batch is {@code DELETE FROM s.t WHERE <predicate> LIMIT ?}
 * ({@code phoenix-delete-limit}); the Phoenix grammar takes a bind parameter
 * as the limit of a {@code DELETE}. The predicate is on the deleted rows
 * themselves, and no key is needed. With auto commit off, Phoenix reads the
 * rows of the batch and sends their deletes at the commit; the batch size must
 * stay under {@code phoenix.mutate.maxSize}.
 * </p>
 * <p>
 * Phoenix {@code DATE}, {@code TIME} and {@code TIMESTAMP} values hold an
 * instant in milliseconds since the epoch, so the cutoff is bound as the
 * {@link java.sql.Timestamp} of its instant
 * ({@link RowPurgeStatement.TimestampCutoff}), a local cutoff taken in the time
 * zone of the policy.
 * </p>
 * <p>
 * Only user tables ({@code TABLE_TYPE 'u'}) of the global tenant are purged;
 * views, indexes and system tables are {@code UNSUPPORTED}. A table that is not
 * transactional has no row lock and no write conflict: a row that another
 * client changes after the batch read it is deleted with the change, which the
 * plan reports as {@code CONCURRENT_UPDATE_UNDETECTED}. Active
 * ({@code INDEX_STATE 'a'}) global and local secondary indexes count as range
 * indexes; the row key itself does not, so a policy whose expiry column leads
 * the primary key plans with {@code requireIndex: false}. Phoenix has no
 * foreign keys and no triggers. The metadata of every table is read with one
 * {@code SYSTEM.CATALOG} query for each 300 tables.
 * </p>
 */
public class PhoenixRowPurgeSupport implements RowPurgeSupport {

	/** The batch strategy of Phoenix. */
	public static final RowPurgeBatchStrategy STRATEGY = new RowPurgeBatchStrategy("phoenix-delete-limit",
			RowPurgeBatchStrategy.Identity.NATIVE_LIMIT, false, false);

	/** Specific of an index that its reader takes from {@code INDEX_STATE}. */
	static final String INDEX_STATE = "phoenix.indexState";

	private static final int CHUNK = 300;

	private final Dialect dialect;

	public PhoenixRowPurgeSupport(Dialect dialect) {
		this.dialect = dialect;
	}

	private record Found(String type, boolean transactional) {
	}

	@Override
	public List<Inspection> inspect(Connection connection, List<Table> tables) throws SQLException {
		if (tables.isEmpty()) {
			return List.of();
		}
		Map<String, Found> found = new HashMap<>();
		for (int from = 0; from < tables.size(); from += CHUNK) {
			List<Table> chunk = tables.subList(from, Math.min(tables.size(), from + CHUNK));
			StringBuilder sql = new StringBuilder("SELECT TABLE_SCHEM, TABLE_NAME, TABLE_TYPE, TRANSACTIONAL "
					+ "FROM SYSTEM.CATALOG WHERE TENANT_ID IS NULL AND COLUMN_NAME IS NULL AND COLUMN_FAMILY IS NULL "
					+ "AND (");
			for (int i = 0; i < chunk.size(); i++) {
				sql.append(i == 0 ? "" : " OR ").append(chunk.get(i).getSchemaName() == null
						? "(TABLE_SCHEM IS NULL AND TABLE_NAME = ?)"
						: "(TABLE_SCHEM = ? AND TABLE_NAME = ?)");
			}
			sql.append(')');
			try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
				int index = 1;
				for (Table table : chunk) {
					if (table.getSchemaName() != null) {
						statement.setString(index++, table.getSchemaName());
					}
					statement.setString(index++, table.getName());
				}
				try (ResultSet rs = statement.executeQuery()) {
					while (rs.next()) {
						found.put(key(rs.getString(1), rs.getString(2)),
								new Found(rs.getString(3), Boolean.TRUE.equals(rs.getObject(4, Boolean.class))));
					}
				}
			}
		}
		List<Inspection> result = new ArrayList<>();
		for (Table table : tables) {
			if (table.getCatalogName() != null && !table.getCatalogName().isEmpty()) {
				continue; // a tenant sees only its views; their tables belong to the global tenant
			}
			String key = key(table.getSchemaName(), table.getName());
			Found row = found.get(key);
			if (row == null) {
				continue;
			}
			List<RowPurgePlanIssue> issues = new ArrayList<>();
			RowPurgeTableMetadata.Kind kind = kind(row.type(), row.transactional(), issues);
			RowPurgeTableMetadata metadata = new RowPurgeTableMetadata(table, kind,
					kind == RowPurgeTableMetadata.Kind.UNSUPPORTED ? null : STRATEGY, rangeIndexes(table), List.of(),
					List.of(), issues);
			result.add(new Inspection(metadata,
					PhoenixMaintenanceSessionSupport.identity(table.getSchemaName(), table.getName())));
		}
		return result;
	}

	/**
	 * @param type          {@code SYSTEM.CATALOG.TABLE_TYPE}
	 * @param transactional whether the table is transactional
	 * @param issues        diagnostics to add to
	 * @return the kind of the table
	 */
	static RowPurgeTableMetadata.Kind kind(String type, boolean transactional, List<RowPurgePlanIssue> issues) {
		if (!"u".equals(type)) {
			issues.add(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.ERROR, RowPurgePlanIssue.Code.UNSUPPORTED,
					"Row purge does not delete from a Phoenix object of type " + type
							+ "; only user tables (type u) are purged"));
			return RowPurgeTableMetadata.Kind.UNSUPPORTED;
		}
		if (!transactional) {
			issues.add(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.WARNING,
					RowPurgePlanIssue.Code.CONCURRENT_UPDATE_UNDETECTED,
					"The table is not transactional: Phoenix takes no row lock, so a row that another client "
							+ "changes after a batch read it is deleted with the change"));
		}
		return RowPurgeTableMetadata.Kind.REGULAR;
	}

	/** @return the active secondary indexes of the table */
	static Set<String> rangeIndexes(Table table) {
		Set<String> result = new HashSet<>();
		for (Index index : table.getIndexes()) {
			if ("a".equals(index.getSpecifics().get(INDEX_STATE))) {
				result.add(index.getName());
			}
		}
		return result;
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return PhoenixMaintenanceSessionSupport.table(connection, schemaName, tableName);
	}

	@Override
	public RowPurgeStatement deleteStatement(RowPurgePlan plan) {
		RowPurgeStatement predicate = predicate(plan);
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		return new RowPurgeStatement("DELETE FROM " + table(plan) + " WHERE " + predicate.sql() + " LIMIT ?",
				parameters);
	}

	@Override
	public RowPurgeStatement countStatement(RowPurgePlan plan, CountMode mode) {
		RowPurgeStatement predicate = predicate(plan);
		if (mode == CountMode.EXACT) {
			return new RowPurgeStatement("SELECT COUNT(*) FROM " + table(plan) + " WHERE " + predicate.sql(),
					predicate.parameters());
		}
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		String expiry = dialect.quoteIdentifier(plan.target().expiryColumn());
		return new RowPurgeStatement("SELECT COUNT(*) FROM (SELECT " + expiry + " FROM " + table(plan) + " WHERE "
				+ predicate.sql() + " LIMIT ?) s", parameters);
	}

	/** The shared predicate, with the cutoff as the timestamp of its instant. */
	private RowPurgeStatement predicate(RowPurgePlan plan) {
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		RowPurgeStatement.TimestampCutoff cutoff = new RowPurgeStatement.TimestampCutoff(plan.policy().timeZone());
		List<Object> parameters = new ArrayList<>();
		for (Object parameter : predicate.parameters()) {
			parameters.add(parameter == RowPurgeStatement.Marker.CUTOFF ? cutoff : parameter);
		}
		return new RowPurgeStatement(predicate.sql(), parameters);
	}

	@Override
	public boolean isInJvmRunLock() {
		return true;
	}

	/** {@code TIM01} (operation timed out) is a statement timeout. */
	@Override
	public FailureKind classify(SQLException e) {
		if (e instanceof SQLTimeoutException || "TIM01".equals(e.getSQLState())) {
			return FailureKind.STATEMENT_TIMEOUT;
		}
		return RowPurgeSupport.super.classify(e);
	}

	private String table(RowPurgePlan plan) {
		String name = dialect.quoteIdentifier(plan.target().tableName());
		return plan.target().schemaName() == null ? name
				: dialect.quoteIdentifier(plan.target().schemaName()) + "." + name;
	}

	private static String key(String schema, String table) {
		return Objects.toString(schema, "") + "\n" + table;
	}
}
