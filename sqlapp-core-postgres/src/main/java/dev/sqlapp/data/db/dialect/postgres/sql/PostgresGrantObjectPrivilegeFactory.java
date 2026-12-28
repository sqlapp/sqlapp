/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.Postgres170;
import dev.sqlapp.data.db.dialect.postgres.Postgres92;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.ObjectPrivilege;

/**
 * GRANT of one privilege on a table, view, sequence, domain, type, schema,
 * database, tablespace, foreign-data wrapper or foreign server. The kind is the specifics value
 * {@value #OBJECT_TYPE}; without it the object is a table or view.
 */
public class PostgresGrantObjectPrivilegeFactory extends SimpleSqlFactory<ObjectPrivilege, PostgresSqlBuilder> {

	/** Specifics key of the kind of the object. */
	public static final String OBJECT_TYPE = "OBJECT_TYPE";

	private static final Map<String, Set<String>> PRIVILEGES = Map.of("TABLE",
			Set.of("SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER", "MAINTAIN"), "SEQUENCE",
			Set.of("USAGE", "SELECT", "UPDATE"), "DOMAIN", Set.of("USAGE"), "TYPE", Set.of("USAGE"), "SCHEMA",
			Set.of("CREATE", "USAGE"), "FOREIGN DATA WRAPPER", Set.of("USAGE"), "FOREIGN SERVER", Set.of("USAGE"), "DATABASE",
			Set.of("CREATE", "CONNECT", "TEMPORARY", "TEMP"), "TABLESPACE", Set.of("CREATE"));

	protected boolean isGrant() {
		return true;
	}

	@Override
	public List<SqlOperation> createSql(final ObjectPrivilege privilege) {
		PostgresSecuritySql.checkState(privilege.getState(), isGrant());
		final String type = type(privilege.getSpecifics().get(OBJECT_TYPE));
		final String action = action(getDialect(), type, privilege.getPrivilege());
		String name = privilege.getObjectName();
		if ("SCHEMA".equals(type) && (name == null || name.isBlank())) {
			name = privilege.getSchemaName();
		}
		PostgresSecuritySql.require(name, "Object privilege requires objectName");
		final String grantee = PostgresSecuritySql.require(privilege.getGranteeName(),
				"Object privilege requires a grantee");
		PostgresSecuritySql.checkGrantOption(isGrant(), grantee, privilege.isGrantable());
		final PostgresSqlBuilder builder = createSqlBuilder();
		builder._add(isGrant() ? "GRANT " : "REVOKE ")._add(action)._add(" ON ")._add(type)._add(" ");
		final boolean inSchema = Set.of("TABLE", "SEQUENCE", "DOMAIN", "TYPE").contains(type);
		if (inSchema && getOptions().isDecorateSchemaName() && privilege.getSchemaName() != null
				&& !privilege.getSchemaName().isEmpty()) {
			builder._add(PostgresSecuritySql.quote(privilege.getSchemaName()))._add(".");
		}
		builder._add(PostgresSecuritySql.quote(name))._add(isGrant() ? " TO " : " FROM ")
				._add(PostgresSecuritySql.grantee(grantee));
		if (isGrant() && privilege.isGrantable()) {
			builder._add(" WITH GRANT OPTION");
		}
		final List<SqlOperation> operations = new ArrayList<>();
		addSql(operations, builder, isGrant() ? SqlType.GRANT : SqlType.REVOKE, privilege);
		return operations;
	}

	private String type(final String value) {
		final String type = value == null || value.isBlank() ? "TABLE" : value.trim().toUpperCase(Locale.ROOT);
		if (!PRIVILEGES.containsKey(type)) {
			throw new IllegalArgumentException("PostgreSQL object privileges do not support " + OBJECT_TYPE + " " + value);
		}
		if (Set.of("DOMAIN", "TYPE").contains(type) && !(getDialect() instanceof Postgres92)) {
			throw new IllegalArgumentException("Privileges on a " + type + " require PostgreSQL 9.2 or later");
		}
		return type;
	}

	private static String action(final Dialect dialect, final String type, final String privilege) {
		final String action = PostgresSecuritySql.require(privilege, "Object privilege requires a privilege").trim()
				.toUpperCase(Locale.ROOT);
		if ("ALL".equals(action) || "ALL PRIVILEGES".equals(action)) {
			return "ALL PRIVILEGES";
		}
		if (!PRIVILEGES.get(type).contains(action)) {
			throw new IllegalArgumentException("PostgreSQL has no privilege " + privilege + " on a " + type);
		}
		if ("MAINTAIN".equals(action) && !(dialect instanceof Postgres170)) {
			throw new IllegalArgumentException("The MAINTAIN privilege requires PostgreSQL 17 or later");
		}
		return action;
	}
}
