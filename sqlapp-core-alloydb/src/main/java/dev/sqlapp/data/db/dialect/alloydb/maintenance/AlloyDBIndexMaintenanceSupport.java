/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.alloydb.maintenance;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.postgres.maintenance.PostgresIndexMaintenanceSupport;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Index maintenance on AlloyDB, as on PostgreSQL.
 * <p>
 * The tables of the {@code google_ml_integration} extension, which Omni installs
 * in its default database, are left out: the owner of the application tables
 * does not own them, so a policy for the whole database would always fail on
 * them. ScaNN indexes are listed as excluded, like
 * every index method other than B-tree.
 * </p>
 */
public class AlloyDBIndexMaintenanceSupport extends PostgresIndexMaintenanceSupport {

	private static final String PRODUCT_SCHEMA = "google_ml";

	public AlloyDBIndexMaintenanceSupport() {
		super("AlloyDB");
	}

	@Override
	public List<TableIdentity> tables(Connection connection) throws SQLException {
		return super.tables(connection).stream().filter(t -> !PRODUCT_SCHEMA.equals(t.schemaName())).toList();
	}
}
