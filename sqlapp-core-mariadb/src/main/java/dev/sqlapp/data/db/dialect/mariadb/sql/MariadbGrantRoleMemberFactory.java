/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.sql;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import dev.sqlapp.data.db.dialect.mariadb.Mariadb10_11;
import dev.sqlapp.data.db.dialect.mariadb.Mariadb10_20;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlAccount;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoleMember;

/** MariaDB direct role edges; default changes and admin downgrades are explicit. */
public class MariadbGrantRoleMemberFactory extends SimpleSqlFactory<RoleMember, MySqlSqlBuilder> {
	protected boolean isGrant() {
		return true;
	}

	@Override
	public List<SqlOperation> createSql(final RoleMember member) {
		return membershipSql(member, true);
	}

	private List<SqlOperation> membershipSql(final RoleMember member, final boolean warnDefault) {
		validate(member);
		final var builder = createSqlBuilder();
		if (warnDefault && member.isDefault())
			builder._add("-- WARNING: Membership SQL leaves saved default roles unchanged; use createRestoreSql or createDefaultRoleSql to apply defaults.\n");
		builder._add(isGrant() ? "GRANT " : "REVOKE ")._add(roleSql(member.getMemberRoleName()))
				._add(isGrant() ? " TO " : " FROM ")._add(granteeSql(member));
		if (isGrant() && member.isAdmin())
			builder._add(" WITH ADMIN OPTION");
		final List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, isGrant() ? SqlType.GRANT : SqlType.REVOKE, member);
		return result;
	}

	/** Change only ADMIN OPTION; disabling it preserves the role membership. */
	public List<SqlOperation> createAdminOptionSql(final RoleMember member, final boolean enabled) {
		validate(member);
		final var builder = createSqlBuilder();
		builder._add(enabled ? "GRANT " : "REVOKE ADMIN OPTION FOR ")._add(roleSql(member.getMemberRoleName()))
				._add(enabled ? " TO " : " FROM ")._add(granteeSql(member));
		if (enabled)
			builder._add(" WITH ADMIN OPTION");
		final List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, enabled ? SqlType.GRANT : SqlType.REVOKE, member);
		return result;
	}

	/** Set one user's default role after granting it, or clear it with a null role. */
	public List<SqlOperation> createDefaultRoleSql(final String account, final String roleName) {
		if (!supportsDefaults())
			throw new IllegalArgumentException("SET DEFAULT ROLE requires MariaDB 10.1.1 or later; provide the 10.1 patch version for offline resolution");
		final var builder = createSqlBuilder();
		builder._add("SET DEFAULT ROLE ")._add(roleName == null ? "NONE" : roleSql(roleName))
				._add(" FOR ")._add(MySqlAccount.sql(account));
		final List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, SqlType.GRANT, new RoleMember().setGranteeName(account));
		return result;
	}

	/**
	 * Restore supplied direct edges, their exact admin flags, and user defaults.
	 * Supply ALL direct memberships for every included recipient. Omitted recipients
	 * are untouched; unrelated existing edges are not revoked. No SQL is executed.
	 */
	public List<SqlOperation> createRestoreSql(final Collection<RoleMember> completeMemberships) {
		if (!isGrant())
			throw new IllegalStateException("Role restoration requires the GRANT factory");
		final Map<String, Map<String, RoleMember>> recipients = new TreeMap<>();
		for (final var member : completeMemberships) {
			validate(member);
			final String recipient = granteeSql(member);
			final String role = roleSql(member.getMemberRoleName());
			final var previous = recipients.computeIfAbsent(recipient, key -> new TreeMap<>()).putIfAbsent(role, member);
			if (previous != null && (previous.isAdmin() != member.isAdmin() || previous.isDefault() != member.isDefault()))
				throw new IllegalArgumentException("Conflicting MariaDB role membership for " + recipient + ": " + role);
		}
		for (final var roles : recipients.values())
			if (roles.values().stream().filter(RoleMember::isDefault).count() > 1)
				throw new IllegalArgumentException("MariaDB permits only one default role per user");
		final List<SqlOperation> result = new ArrayList<>();
		for (final var roles : recipients.values())
			for (final var member : roles.values()) {
				result.addAll(membershipSql(member, false));
				if (!member.isAdmin())
					result.addAll(createAdminOptionSql(member, false));
			}
		if (supportsDefaults())
			for (final var roles : recipients.values()) {
				final var first = roles.values().iterator().next();
				if (!roleGrantee(first)) {
					final String defaultRole = roles.values().stream().filter(RoleMember::isDefault)
							.map(RoleMember::getMemberRoleName).findFirst().orElse(null);
					result.addAll(createDefaultRoleSql(first.getGranteeName(), defaultRole));
				}
			}
		return result;
	}

	private void validate(final RoleMember member) {
		if (getDialect().getCatalogReader().getRoleMemberReader() == null)
			throw new IllegalArgumentException("Role membership requires MariaDB 10.0.5 or later");
		roleSql(member.getMemberRoleName());
		granteeSql(member);
		if (roleGrantee(member) && member.getMemberRoleName().equals(member.getGranteeName()))
			throw new IllegalArgumentException("A MariaDB role cannot be granted to itself");
		if (member.isDefault() && (roleGrantee(member) || !supportsDefaults()))
			throw new IllegalArgumentException("Default roles require a user grantee and MariaDB 10.1.1 or later");
	}

	private boolean supportsDefaults() {
		return getDialect() instanceof Mariadb10_11 || getDialect() instanceof Mariadb10_20;
	}

	private boolean roleGrantee(final RoleMember member) {
		final String kind = member.getSpecifics().get("GRANTEE_KIND");
		if (kind != null && !"USER".equals(kind) && !"ROLE".equals(kind))
			throw new IllegalArgumentException("MariaDB membership GRANTEE_KIND must be USER or ROLE");
		if ("USER".equals(kind) && member.getGrantee() instanceof Role)
			throw new IllegalArgumentException("MariaDB membership USER kind conflicts with a Role grantee");
		return "ROLE".equals(kind) || member.getGrantee() instanceof Role;
	}

	private String granteeSql(final RoleMember member) {
		return roleGrantee(member) ? roleSql(member.getGranteeName()) : MySqlAccount.sql(member.getGranteeName());
	}

	private String roleSql(final String name) {
		if (name == null || name.isBlank())
			throw new IllegalArgumentException("MariaDB role name is required");
		return getDialect().quoteIdentifier(name);
	}
}
