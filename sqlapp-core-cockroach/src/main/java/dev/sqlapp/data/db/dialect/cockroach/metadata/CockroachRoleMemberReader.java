/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.RoleMemberReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.RoleMember;

/** Reads CockroachDB direct role memberships from {@code pg_catalog.pg_auth_members}. */
public class CockroachRoleMemberReader extends RoleMemberReader {
	public CockroachRoleMemberReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<RoleMember> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<RoleMember> result = new ArrayList<>();
		try (var statement = connection.createStatement();
				var rows = statement.executeQuery(
						"SELECT grp.rolname AS role_name, gep.rolname AS grantee, "
								+ "grt.rolname AS grantor_name, am.admin_option "
								+ "FROM pg_catalog.pg_auth_members am "
								+ "JOIN pg_catalog.pg_roles grp ON am.roleid = grp.oid "
								+ "JOIN pg_catalog.pg_roles gep ON am.member = gep.oid "
								+ "LEFT JOIN pg_catalog.pg_roles grt ON am.grantor = grt.oid "
								+ "ORDER BY gep.rolname, grp.rolname")) {
			while (rows.next()) {
				final String grantee = rows.getString("grantee");
				if (!CockroachMetadata.matches(context, "grantee", grantee)) {
					continue;
				}
				final RoleMember member = new RoleMember();
				member.setMemberRoleName(rows.getString("role_name"));
				member.setGranteeName(grantee);
				member.setAdmin(rows.getBoolean("admin_option"));
				final String grantor = rows.getString("grantor_name");
				if (grantor != null) {
					member.getSpecifics().put(GRANTOR, grantor);
				}
				result.add(member);
			}
		} catch (SQLException e) {
			throw new IllegalStateException("Cannot read CockroachDB role memberships", e);
		}
		return result;
	}
}
