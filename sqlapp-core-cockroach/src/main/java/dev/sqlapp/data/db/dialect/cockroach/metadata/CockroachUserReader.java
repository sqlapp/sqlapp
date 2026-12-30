/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.UserReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.User;

/** Reads CockroachDB login users from {@code pg_catalog.pg_user} and {@code pg_catalog.pg_roles}. */
public class CockroachUserReader extends UserReader {
	public CockroachUserReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<User> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<User> result = new ArrayList<>();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT u.usename, u.usesysid, u.usecreatedb, u.usesuper, u.useconfig, "
								+ "r.rolinherit, r.rolcreaterole, r.rolconnlimit, r.rolreplication, "
								+ "r.rolbypassrls, r.rolvaliduntil, "
								+ "pg_catalog.shobj_description(u.usesysid, 'pg_authid') AS remarks "
								+ "FROM pg_catalog.pg_user u "
								+ "JOIN pg_catalog.pg_roles r ON u.usesysid = r.oid "
								+ "ORDER BY u.usename")) {
			while (rows.next()) {
				final String name = rows.getString("usename");
				if (!CockroachMetadata.matches(context, "userName", name)) {
					continue;
				}
				final User user = new User(name);
				user.setId(rows.getString("usesysid"));
				putBoolean(user, "createdb", rows.getBoolean("usecreatedb"));
				putBoolean(user, "superuser", rows.getBoolean("usesuper"));
				putBoolean(user, "inherit", rows.getBoolean("rolinherit"));
				putBoolean(user, "createrole", rows.getBoolean("rolcreaterole"));
				user.getSpecifics().put("connection limit", Integer.toString(rows.getInt("rolconnlimit")));
				putBoolean(user, "replication", rows.getBoolean("rolreplication"));
				putBoolean(user, "bypassrls", rows.getBoolean("rolbypassrls"));
				putIfNotNull(user, "valid until", rows.getString("rolvaliduntil"));
				putIfNotNull(user, "config", rows.getString("useconfig"));
				user.setRemarks(rows.getString("remarks"));
				result.add(user);
			}
		} catch (SQLException e) {
			throw new IllegalStateException("Cannot read CockroachDB users", e);
		}
		return result;
	}

	private static void putBoolean(final User user, final String key, final boolean value) {
		user.getSpecifics().put(key, Boolean.toString(value));
	}

	private static void putIfNotNull(final User user, final String key, final String value) {
		if (value != null) {
			user.getSpecifics().put(key, value);
		}
	}
}
