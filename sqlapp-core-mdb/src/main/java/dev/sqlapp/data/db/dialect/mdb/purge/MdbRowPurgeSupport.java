/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-mdb.
 */
package dev.sqlapp.data.db.dialect.mdb.purge;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.github.spannm.jackcess.Database;
import io.github.spannm.jackcess.Relationship;
import io.github.spannm.jackcess.TableMetaData;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mdb.MdbFileLoader;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeBatchStrategy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlan;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeStatement;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableMetadata;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Table;

/**
 * Row purge on Microsoft Access files (.mdb and .accdb) through UCanAccess.
 * <p>
 * A batch is {@code DELETE FROM [t] WHERE <predicate> LIMIT ?}
 * ({@code ucanaccess-delete-limit}): UCanAccess runs it on its SQL mirror,
 * which takes {@code LIMIT} with a parameter, and writes the deleted rows to
 * the file at the commit; a rollback leaves the file as it was. The predicate
 * is on the deleted rows themselves, and no key is needed. Verified with
 * UCanAccess 5.4.
 * </p>
 * <p>
 * Local tables are purged; linked tables and the tables that UCanAccess could
 * not load are {@code UNSUPPORTED}. Every Access index is ordered and counts as
 * a range index. A relationship with referential integrity is an incoming
 * foreign key, and the file deletes the related rows of one with cascading
 * deletes. UCanAccess does not run data macros, so a delete data macro of
 * Access does not run for the deleted rows.
 * </p>
 * <p>
 * The plan warns with {@code CONCURRENT_UPDATE_UNDETECTED}: UCanAccess does not
 * take the locks of Microsoft Access, so a change that another program, such
 * as Access itself, makes to the file during the run is not detected. Another
 * connection of this JVM that writes the same file while a batch runs is no
 * safer: with UCanAccess 5.4.0 its commit fails to reach the file and
 * deadlocks with the batch. Run the purge when nothing else writes the file.
 * With a cascading relationship, the file deletes the related rows itself, and
 * UCanAccess logs a harmless "persistence mismatch" for the rows that it then
 * finds already deleted. The run lock is in this JVM only. The metadata of
 * every table is read from the open file without SQL.
 * </p>
 */
public class MdbRowPurgeSupport implements RowPurgeSupport {

	/** The batch strategy of Access through UCanAccess. */
	public static final RowPurgeBatchStrategy STRATEGY = new RowPurgeBatchStrategy("ucanaccess-delete-limit",
			RowPurgeBatchStrategy.Identity.NATIVE_LIMIT, false, false);

	private final Dialect dialect;

	public MdbRowPurgeSupport(Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public List<Inspection> inspect(Connection connection, List<Table> tables) throws SQLException {
		if (tables.isEmpty()) {
			return List.of();
		}
		Database database = MdbMaintenanceSessionSupport.database(connection);
		if (database == null) {
			throw new SQLException("Row purge on Access needs a UCanAccess connection");
		}
		try {
			Map<String, List<ForeignKeyConstraint>> incoming = new HashMap<>();
			for (Relationship relationship : database.getRelationships()) {
				if (!relationship.hasReferentialIntegrity()) {
					continue; // Access does not check the relationship
				}
				ForeignKeyConstraint fk = new ForeignKeyConstraint(relationship.getName());
				fk.setTableName(relationship.getToTable().getName());
				fk.setDeleteRule(relationship.cascadeDeletes() ? CascadeRule.Cascade
						: relationship.cascadeNullOnDelete() ? CascadeRule.SetNull : CascadeRule.Restrict);
				incoming.computeIfAbsent(key(relationship.getFromTable().getName()), k -> new ArrayList<>()).add(fk);
			}
			List<Inspection> result = new ArrayList<>();
			for (Table table : tables) {
				TableMetaData metadata = database.getTableMetaData(table.getName());
				if (metadata == null) {
					continue;
				}
				List<RowPurgePlanIssue> issues = new ArrayList<>();
				String reason = metadata.isLinked() ? "a linked table of " + metadata.getLinkedDbName()
						: metadata.isSystem() ? "a system table"
								: Boolean.TRUE.equals(table.getSpecifics().get(MdbFileLoader.UNRESOLVED_TABLE))
										? "a table that UCanAccess could not load"
										: null;
				Set<String> rangeIndexes = new HashSet<>();
				if (reason != null) {
					issues.add(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.ERROR,
							RowPurgePlanIssue.Code.UNSUPPORTED, "Row purge does not delete from " + reason));
				} else {
					issues.add(new RowPurgePlanIssue(RowPurgePlanIssue.Severity.WARNING,
							RowPurgePlanIssue.Code.CONCURRENT_UPDATE_UNDETECTED,
							"UCanAccess does not take the locks of Microsoft Access: a change that another program "
									+ "makes to the file during the run is not detected, and another connection "
									+ "writing the file can deadlock UCanAccess; run the purge when nothing else "
									+ "writes the file"));
					Set<String> physical = new HashSet<>();
					for (var index : database.getTable(metadata.getName()).getIndexes()) {
						physical.add(index.getName().toUpperCase(Locale.ROOT));
					}
					for (Index index : table.getIndexes()) {
						if (physical.contains(index.getName().toUpperCase(Locale.ROOT))) {
							rangeIndexes.add(index.getName());
						}
					}
				}
				boolean supported = reason == null;
				RowPurgeTableMetadata purge = new RowPurgeTableMetadata(table,
						supported ? RowPurgeTableMetadata.Kind.REGULAR : RowPurgeTableMetadata.Kind.UNSUPPORTED,
						supported ? STRATEGY : null, rangeIndexes,
						incoming.getOrDefault(key(metadata.getName()), List.of()), List.of(), issues);
				result.add(new Inspection(purge,
						MdbMaintenanceSessionSupport.identity(table.getSchemaName(), metadata.getName())));
			}
			return result;
		} catch (IOException e) {
			throw new SQLException("The Access tables cannot be read: " + e.getMessage(), e);
		}
	}

	@Override
	public TableIdentity resolveTable(Connection connection, String schemaName, String tableName) throws SQLException {
		return new MdbMaintenanceSessionSupport().resolveTable(connection, schemaName, tableName);
	}

	@Override
	public RowPurgeStatement deleteStatement(RowPurgePlan plan) {
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		return new RowPurgeStatement("DELETE FROM " + table(plan) + " WHERE " + predicate.sql() + " LIMIT ?",
				parameters);
	}

	@Override
	public RowPurgeStatement countStatement(RowPurgePlan plan, CountMode mode) {
		RowPurgeStatement predicate = RowPurgeStatement.predicate(plan, dialect::quoteIdentifier);
		if (mode == CountMode.EXACT) {
			return new RowPurgeStatement("SELECT COUNT(*) FROM " + table(plan) + " WHERE " + predicate.sql(),
					predicate.parameters());
		}
		List<Object> parameters = new ArrayList<>(predicate.parameters());
		parameters.add(RowPurgeStatement.Marker.LIMIT);
		return new RowPurgeStatement("SELECT COUNT(*) FROM (SELECT " + dialect.quoteIdentifier(plan.target().expiryColumn())
				+ " FROM " + table(plan) + " WHERE " + predicate.sql() + " LIMIT ?) s", parameters);
	}

	@Override
	public boolean isInJvmRunLock() {
		return true;
	}

	/** Access has no schemas: the table is named alone. */
	private String table(RowPurgePlan plan) {
		return dialect.quoteIdentifier(plan.target().tableName());
	}

	private static String key(String table) {
		return table.toUpperCase(Locale.ROOT);
	}
}
