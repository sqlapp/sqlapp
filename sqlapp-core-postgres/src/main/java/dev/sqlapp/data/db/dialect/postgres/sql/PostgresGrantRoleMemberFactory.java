/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.postgres.Postgres160;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.RoleMember;

/**
 * GRANT of a role to a role or user. PostgreSQL 16 and later also restore the
 * {@code INHERIT} and {@code SET} options of the membership.
 */
public class PostgresGrantRoleMemberFactory extends SimpleSqlFactory<RoleMember, PostgresSqlBuilder> {

	/** Specifics key of {@code pg_auth_members.inherit_option}. */
	public static final String INHERIT_OPTION = "inherit_option";
	/** Specifics key of {@code pg_auth_members.set_option}. */
	public static final String SET_OPTION = "set_option";

	protected boolean isGrant() {
		return true;
	}

	@Override
	public List<SqlOperation> createSql(final RoleMember member) {
		final String role = PostgresSecuritySql.require(member.getMemberRoleName(),
				"Role membership requires the granted role");
		final String grantee = PostgresSecuritySql.require(member.getGranteeName(),
				"Role membership requires a grantee");
		final PostgresSqlBuilder builder = createSqlBuilder();
		builder._add(isGrant() ? "GRANT " : "REVOKE ")._add(PostgresSecuritySql.quote(role))
				._add(isGrant() ? " TO " : " FROM ")._add(PostgresSecuritySql.quote(grantee));
		if (isGrant()) {
			addOptions(member, role, builder);
		}
		final List<SqlOperation> operations = new ArrayList<>();
		addSql(operations, builder, isGrant() ? SqlType.GRANT : SqlType.REVOKE, member);
		return operations;
	}

	private void addOptions(final RoleMember member, final String role, final PostgresSqlBuilder builder) {
		final String inherit = member.getSpecifics().get(INHERIT_OPTION);
		final String set = member.getSpecifics().get(SET_OPTION);
		final boolean inheritOption = PostgresSecuritySql.flag(role, INHERIT_OPTION, inherit, true);
		final boolean setOption = PostgresSecuritySql.flag(role, SET_OPTION, set, true);
		if (getDialect() instanceof Postgres160) {
			final List<String> options = new ArrayList<>();
			if (member.isAdmin()) {
				options.add("ADMIN TRUE");
			}
			// Without INHERIT the server uses the INHERIT attribute of the grantee.
			if (inherit != null) {
				options.add("INHERIT " + (inheritOption ? "TRUE" : "FALSE"));
			}
			if (!setOption) {
				options.add("SET FALSE");
			}
			if (!options.isEmpty()) {
				builder._add(" WITH ")._add(String.join(", ", options));
			}
			return;
		}
		if (!inheritOption || !setOption) {
			throw new IllegalArgumentException("Membership in " + role
					+ " has INHERIT FALSE or SET FALSE, which require PostgreSQL 16 or later");
		}
		if (member.isAdmin()) {
			builder._add(" WITH ADMIN OPTION");
		}
	}
}
