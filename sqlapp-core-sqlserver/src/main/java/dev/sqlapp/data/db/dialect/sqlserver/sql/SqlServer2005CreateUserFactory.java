/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sqlserver.sql;

import static dev.sqlapp.data.db.dialect.sqlserver.sql.SqlServerPrincipalNames.quote;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import dev.sqlapp.data.db.dialect.sqlserver.util.SqlServerSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.User;

/** Database users mapped to an existing login, or explicitly without login. */
public class SqlServer2005CreateUserFactory extends SimpleSqlFactory<User, SqlServerSqlBuilder> {
	private static final Set<String> BUILTIN = Set.of("dbo", "guest", "sys", "information_schema");
	private static final Set<String> SPECIFICS = Set.of("type", "authentication_type", "owning_user_name", "owning_principal_id");

	protected boolean isCreate() { return true; }

	@Override
	public List<SqlOperation> createSql(final User user) {
		final String name = quote(user.getName(), "user name");
		if (BUILTIN.contains(user.getName().toLowerCase(Locale.ROOT)))
			throw new IllegalArgumentException("SQL Server built-in database users cannot be created or dropped");
		final String type = user.getSpecifics().get("type");
		if (type == null && user.getId() != null)
			throw new IllegalArgumentException("Unclassified SQL Server user metadata requires specifics.type=SQL_USER");
		if (type != null && !"SQL_USER".equals(type) && !"S".equals(type))
			throw new IllegalArgumentException("Only SQL Server SQL_USER database principals are supported");
		final var builder = createSqlBuilder()._add(isCreate() ? "CREATE USER " : "DROP USER ")._add(name);
		if (isCreate()) {
			if (user.getPassword() != null || user.isAdmin() || user.getLockedAt() != null || user.getExpiredAt() != null
					|| user.getRemarks() != null || !SPECIFICS.containsAll(user.getSpecifics().keySet()))
				throw new IllegalArgumentException("SQL Server CREATE USER supports only login mapping, WITHOUT LOGIN and default schema; authentication, grants and comments require separate DDL");
			final String authentication = user.getSpecifics().get("authentication_type");
			if (authentication != null && !"NONE".equals(authentication) && !"INSTANCE".equals(authentication))
				throw new IllegalArgumentException("Contained, Windows and external authentication require separate user DDL");
			final String login = user.getLoginUserName();
			if (login != null) {
				if ("NONE".equals(authentication))
					throw new IllegalArgumentException("A WITHOUT LOGIN user cannot specify loginUserName");
				builder._add(" FOR LOGIN ")._add(quote(login, "login name"));
			} else {
				if ("INSTANCE".equals(authentication) || authentication == null && (user.getId() != null || type != null))
					throw new IllegalArgumentException("SQL Server login mapping is missing or invisible; supply loginUserName, or explicitly confirm authentication_type=NONE for a WITHOUT LOGIN user");
				builder._add(" WITHOUT LOGIN");
			}
			if (user.getDefaultSchemaName() != null)
				builder._add(" WITH DEFAULT_SCHEMA = ")._add(quote(user.getDefaultSchemaName(), "default schema name"));
		}
		final List<SqlOperation> result = new ArrayList<>();
		addSql(result, builder, isCreate() ? SqlType.CREATE : SqlType.DROP, user);
		return result;
	}
}
