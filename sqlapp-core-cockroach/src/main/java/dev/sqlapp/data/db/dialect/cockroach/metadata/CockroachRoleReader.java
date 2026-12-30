/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.RoleReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Role;

/** Reads CockroachDB non-login roles from {@code pg_catalog.pg_roles}. */
public class CockroachRoleReader extends RoleReader {
	public CockroachRoleReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Role> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Role> result = new ArrayList<>();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT r.oid, r.rolname, r.rolsuper, r.rolinherit, r.rolcreaterole, r.rolcreatedb, "
								+ "r.rolcanlogin, r.rolconnlimit, r.rolreplication, r.rolbypassrls, "
								+ "r.rolvaliduntil, r.rolconfig, "
								+ "pg_catalog.shobj_description(r.oid, 'pg_authid') AS remarks "
								+ "FROM pg_catalog.pg_roles r "
								+ "WHERE r.rolcanlogin = false ORDER BY r.rolname")) {
			while (rows.next()) {
				final String name = rows.getString("rolname");
				if (!CockroachMetadata.matches(context, "roleName", name)) {
					continue;
				}
				final Role role = new Role(name);
				role.setId(rows.getString("oid"));
				putBoolean(role, "superuser", rows.getBoolean("rolsuper"));
				putBoolean(role, "inherit", rows.getBoolean("rolinherit"));
				putBoolean(role, "createrole", rows.getBoolean("rolcreaterole"));
				putBoolean(role, "createdb", rows.getBoolean("rolcreatedb"));
				putBoolean(role, "login", rows.getBoolean("rolcanlogin"));
				role.getSpecifics().put("connection limit", Integer.toString(rows.getInt("rolconnlimit")));
				putBoolean(role, "replication", rows.getBoolean("rolreplication"));
				putBoolean(role, "bypassrls", rows.getBoolean("rolbypassrls"));
				putIfNotNull(role, "valid until", rows.getString("rolvaliduntil"));
				putIfNotNull(role, "config", rows.getString("rolconfig"));
				role.setRemarks(rows.getString("remarks"));
				result.add(role);
			}
		} catch (SQLException e) {
			throw new IllegalStateException("Cannot read CockroachDB roles", e);
		}
		return result;
	}

	private static void putBoolean(final Role role, final String key, final boolean value) {
		role.getSpecifics().put(key, Boolean.toString(value));
	}

	private static void putIfNotNull(final Role role, final String key, final String value) {
		if (value != null) {
			role.getSpecifics().put(key, value);
		}
	}
}
