/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.ColumnPrivilege;

/** GRANT of one privilege on one column of a table or view. */
public class PostgresGrantColumnPrivilegeFactory extends SimpleSqlFactory<ColumnPrivilege, PostgresSqlBuilder> {

	private static final Set<String> PRIVILEGES = Set.of("SELECT", "INSERT", "UPDATE", "REFERENCES");

	protected boolean isGrant() {
		return true;
	}

	@Override
	public List<SqlOperation> createSql(final ColumnPrivilege privilege) {
		PostgresSecuritySql.checkState(privilege.getState(), isGrant());
		final String action = PostgresSecuritySql
				.require(privilege.getPrivilege(), "Column privilege requires a privilege").trim()
				.toUpperCase(Locale.ROOT);
		if (!PRIVILEGES.contains(action)) {
			throw new IllegalArgumentException("PostgreSQL has no column privilege " + privilege.getPrivilege());
		}
		final String table = PostgresSecuritySql.require(privilege.getObjectName(),
				"Column privilege requires a table name");
		final String column = PostgresSecuritySql.require(privilege.getColumnName(),
				"Column privilege requires a column name");
		final String grantee = PostgresSecuritySql.require(privilege.getGranteeName(),
				"Column privilege requires a grantee");
		PostgresSecuritySql.checkGrantOption(isGrant(), grantee, privilege.isGrantable());
		final PostgresSqlBuilder builder = createSqlBuilder();
		builder._add(isGrant() ? "GRANT " : "REVOKE ")._add(action)._add(" (")._add(PostgresSecuritySql.quote(column))
				._add(") ON TABLE ");
		if (getOptions().isDecorateSchemaName() && privilege.getSchemaName() != null
				&& !privilege.getSchemaName().isEmpty()) {
			builder._add(PostgresSecuritySql.quote(privilege.getSchemaName()))._add(".");
		}
		builder._add(PostgresSecuritySql.quote(table))._add(isGrant() ? " TO " : " FROM ")
				._add(PostgresSecuritySql.grantee(grantee));
		if (isGrant() && privilege.isGrantable()) {
			builder._add(" WITH GRANT OPTION");
		}
		final List<SqlOperation> operations = new ArrayList<>();
		addSql(operations, builder, isGrant() ? SqlType.GRANT : SqlType.REVOKE, privilege);
		return operations;
	}
}
