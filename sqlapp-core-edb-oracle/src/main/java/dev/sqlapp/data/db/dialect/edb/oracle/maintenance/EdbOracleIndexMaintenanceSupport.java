/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.edb.oracle.maintenance;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.postgres.maintenance.PostgresIndexMaintenanceSupport;
import dev.sqlapp.data.db.maintenance.TableIdentity;

/**
 * Index maintenance on EDB Postgres Advanced Server, as on PostgreSQL.
 * <p>
 * The tables of the {@code sys} schema, which hold the Oracle-compatible catalog
 * of every database, are left out: the owner of the application tables does not
 * own them, so a policy for the whole database would always fail on them.
 * </p>
 */
public class EdbOracleIndexMaintenanceSupport extends PostgresIndexMaintenanceSupport {

	private static final String PRODUCT_SCHEMA = "sys";

	/** @param product the product name shown in plans and reasons */
	public EdbOracleIndexMaintenanceSupport(String product) {
		super(product);
	}

	@Override
	public List<TableIdentity> tables(Connection connection) throws SQLException {
		return super.tables(connection).stream().filter(t -> !PRODUCT_SCHEMA.equals(t.schemaName())).toList();
	}
}
