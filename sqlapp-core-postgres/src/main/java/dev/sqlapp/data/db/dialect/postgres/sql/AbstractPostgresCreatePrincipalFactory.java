/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.dialect.postgres.Postgres91;
import dev.sqlapp.data.db.dialect.postgres.Postgres95;
import dev.sqlapp.data.db.dialect.postgres.metadata.PostgresUtils;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.util.CommonUtils;

/**
 * CREATE ROLE and CREATE USER from the attributes the readers keep in the
 * specifics. Only attributes that differ from the server default are written.
 */
abstract class AbstractPostgresCreatePrincipalFactory<T extends DbCommonObject<?>>
		extends SimpleSqlFactory<T, PostgresSqlBuilder> {

	/** Settings whose value is a list of quoted names, as in pg_dump. */
	private static final Set<String> LIST_SETTINGS = Set.of("local_preload_libraries", "search_path",
			"session_preload_libraries", "shared_preload_libraries", "temp_tablespaces", "unix_socket_directories");

	/**
	 * @param kind         {@code ROLE} or {@code USER}
	 * @param loginDefault the LOGIN attribute the statement implies
	 * @param password     the password the caller supplied, or {@code null}
	 */
	List<SqlOperation> create(final T obj, final String kind, final String name, final Map<String, String> attributes,
			final boolean loginDefault, final String password, final String remarks) {
		PostgresSecuritySql.require(name, "A PostgreSQL role requires a name");
		PostgresSecuritySql.checkNotReserved(getDialect(), "role", name);
		final List<String> options = new ArrayList<>();
		flag(options, name, attributes, "superuser", false, "SUPERUSER");
		flag(options, name, attributes, "createdb", false, "CREATEDB");
		flag(options, name, attributes, "createrole", false, "CREATEROLE");
		flag(options, name, attributes, "inherit", true, "INHERIT");
		flag(options, name, attributes, "login", loginDefault, "LOGIN");
		if (flag(options, name, attributes, "replication", false, "REPLICATION")
				&& !(getDialect() instanceof Postgres91)) {
			throw new IllegalArgumentException(name + ": REPLICATION requires PostgreSQL 9.1 or later");
		}
		if (flag(options, name, attributes, "bypassrls", false, "BYPASSRLS")
				&& !(getDialect() instanceof Postgres95)) {
			throw new IllegalArgumentException(name + ": BYPASSRLS requires PostgreSQL 9.5 or later");
		}
		final String limit = attributes.get("connection limit");
		if (!CommonUtils.isEmpty(limit) && !"-1".equals(limit.trim())) {
			try {
				options.add("CONNECTION LIMIT " + Integer.parseInt(limit.trim()));
			} catch (final NumberFormatException e) {
				throw new IllegalArgumentException(name + ": connection limit must be an integer: " + limit, e);
			}
		}
		if (!CommonUtils.isEmpty(password)) {
			options.add("PASSWORD " + literal(password));
		}
		final String validUntil = attributes.get("valid until");
		if (!CommonUtils.isEmpty(validUntil)) {
			options.add("VALID UNTIL " + literal(validUntil));
		}
		final String quoted = PostgresSecuritySql.quote(name);
		final List<SqlOperation> operations = new ArrayList<>();
		addSql(operations,
				createSqlBuilder()._add(
						"CREATE " + kind + " " + quoted + (options.isEmpty() ? "" : " WITH " + String.join(" ", options))),
				SqlType.CREATE, obj);
		PostgresUtils.parseRelOption(attributes.get("config"))
				.forEach((setting, value) -> addSql(operations,
						createSqlBuilder()._add("ALTER ROLE " + quoted + " SET " + setting(setting) + " TO "
								+ (LIST_SETTINGS.contains(setting.toLowerCase(java.util.Locale.ROOT)) && !value.isEmpty()
										? value
										: literal(value))),
						SqlType.ALTER, obj));
		if (!CommonUtils.isEmpty(remarks)) {
			addSql(operations, createSqlBuilder()._add("COMMENT ON ROLE " + quoted + " IS " + literal(remarks)),
					SqlType.SET_COMMENT, obj);
		}
		return operations;
	}

	private static boolean flag(final List<String> options, final String name, final Map<String, String> attributes,
			final String key, final boolean defaultValue, final String keyword) {
		final boolean value = PostgresSecuritySql.flag(name, key, attributes.get(key), defaultValue);
		if (value != defaultValue) {
			options.add(value ? keyword : "NO" + keyword);
		}
		return value;
	}

	/** A parameter name; an extension parameter is {@code extension.name}. */
	private static String setting(final String name) {
		final List<String> parts = new ArrayList<>();
		for (final String part : name.split("\\.", -1)) {
			parts.add(PostgresSecuritySql.quote(part));
		}
		return String.join(".", parts);
	}

	private String literal(final String value) {
		return getDialect().toStringLiteral(value);
	}
}
