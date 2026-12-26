/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
 * CREATE and ALTER of roles and users from the attributes the readers keep in
 * the specifics. CREATE writes only attributes that differ from the server
 * default, ALTER only those that differ between the two objects; an absent
 * attribute has the default.
 */
abstract class AbstractPostgresPrincipalFactory<T extends DbCommonObject<?>>
		extends SimpleSqlFactory<T, PostgresSqlBuilder> {

	/** Settings whose value is a list of quoted names, as in pg_dump. */
	private static final Set<String> LIST_SETTINGS = Set.of("local_preload_libraries", "search_path",
			"session_preload_libraries", "shared_preload_libraries", "temp_tablespaces", "unix_socket_directories");

	/** A boolean attribute: its specifics key, its keyword and its default. */
	private record Flag(String key, String keyword, boolean defaultValue) {
	}

	private static final String LOGIN = "login";
	private static final List<Flag> FLAGS = List.of(new Flag("superuser", "SUPERUSER", false),
			new Flag("createdb", "CREATEDB", false), new Flag("createrole", "CREATEROLE", false),
			new Flag("inherit", "INHERIT", true), new Flag(LOGIN, "LOGIN", false),
			new Flag("replication", "REPLICATION", false), new Flag("bypassrls", "BYPASSRLS", false));
	private static final String NO_LIMIT = "-1";
	private static final String FOREVER = "infinity";

	/**
	 * @param kind         {@code ROLE} or {@code USER}
	 * @param loginDefault the LOGIN attribute the statement implies
	 * @param password     the password the caller supplied, or {@code null}
	 */
	List<SqlOperation> create(final T obj, final String kind, final String name, final Map<String, String> attributes,
			final boolean loginDefault, final String password, final String remarks) {
		PostgresSecuritySql.require(name, "A PostgreSQL role requires a name");
		PostgresSecuritySql.checkNotReserved(getDialect(), "role", name);
		final Map<String, String> defaults = Map.of(LOGIN, Boolean.toString(loginDefault));
		final List<String> options = options(name, defaults, attributes, loginDefault, null, password);
		if (FOREVER.equals(attributes.get("valid until"))) {
			// the server keeps an explicit infinity apart from no expiry
			options.add("VALID UNTIL " + literal(FOREVER));
		}
		final String quoted = PostgresSecuritySql.quote(name);
		final List<SqlOperation> operations = new ArrayList<>();
		add(operations, "CREATE " + kind + " " + quoted + with(options), SqlType.CREATE, obj);
		addSettings(operations, quoted, null, attributes.get("config"), obj);
		if (!CommonUtils.isEmpty(remarks)) {
			add(operations, "COMMENT ON ROLE " + quoted + " IS " + literal(remarks), SqlType.SET_COMMENT, obj);
		}
		return operations;
	}

	/** The statements that turn one role into the other. */
	List<SqlOperation> alter(final T target, final String originalName, final String name,
			final Map<String, String> original, final Map<String, String> attributes, final boolean loginDefault,
			final String originalPassword, final String password, final String originalRemarks, final String remarks) {
		PostgresSecuritySql.require(originalName, "A PostgreSQL role requires a name");
		PostgresSecuritySql.require(name, "A PostgreSQL role requires a name");
		PostgresSecuritySql.checkNotReserved(getDialect(), "role", originalName);
		PostgresSecuritySql.checkNotReserved(getDialect(), "role", name);
		final List<SqlOperation> operations = new ArrayList<>();
		final String quoted = PostgresSecuritySql.quote(name);
		if (!originalName.equals(name)) {
			add(operations, "ALTER ROLE " + PostgresSecuritySql.quote(originalName) + " RENAME TO " + quoted,
					SqlType.ALTER, target);
		}
		final List<String> options = options(name, original, attributes, loginDefault, originalPassword, password);
		if (!options.isEmpty()) {
			add(operations, "ALTER ROLE " + quoted + with(options), SqlType.ALTER, target);
		}
		addSettings(operations, quoted, original.get("config"), attributes.get("config"), target);
		if (PostgresSecuritySql.commentChanged(originalRemarks, remarks)) {
			add(operations,
					"COMMENT ON ROLE " + quoted + " IS " + (CommonUtils.isEmpty(remarks) ? "NULL" : literal(remarks)),
					SqlType.SET_COMMENT, target);
		}
		return operations;
	}

	/** The options that differ between the two sets of attributes. */
	private List<String> options(final String name, final Map<String, String> original,
			final Map<String, String> attributes, final boolean loginDefault, final String originalPassword,
			final String password) {
		final List<String> options = new ArrayList<>();
		for (final Flag flag : FLAGS) {
			final boolean defaultValue = LOGIN.equals(flag.key()) ? loginDefault : flag.defaultValue();
			final boolean before = PostgresSecuritySql.flag(name, flag.key(), original.get(flag.key()), defaultValue);
			final boolean after = PostgresSecuritySql.flag(name, flag.key(), attributes.get(flag.key()), defaultValue);
			if (before != after) {
				checkVersion(name, flag.keyword());
				options.add(after ? flag.keyword() : "NO" + flag.keyword());
			}
		}
		final int limit = limit(name, attributes);
		if (limit != limit(name, original)) {
			options.add("CONNECTION LIMIT " + limit);
		}
		if (!CommonUtils.isEmpty(password) && !password.equals(originalPassword)) {
			options.add("PASSWORD " + literal(password));
		}
		final String validUntil = value(attributes, "valid until", FOREVER);
		if (!validUntil.equals(value(original, "valid until", FOREVER))) {
			options.add("VALID UNTIL " + literal(validUntil));
		}
		return options;
	}

	private void checkVersion(final String name, final String keyword) {
		if ("REPLICATION".equals(keyword) && !(getDialect() instanceof Postgres91)) {
			throw new IllegalArgumentException(name + ": REPLICATION requires PostgreSQL 9.1 or later");
		}
		if ("BYPASSRLS".equals(keyword) && !(getDialect() instanceof Postgres95)) {
			throw new IllegalArgumentException(name + ": BYPASSRLS requires PostgreSQL 9.5 or later");
		}
	}

	private static int limit(final String name, final Map<String, String> attributes) {
		final String limit = value(attributes, "connection limit", NO_LIMIT);
		try {
			return Integer.parseInt(limit.trim());
		} catch (final NumberFormatException e) {
			throw new IllegalArgumentException(name + ": connection limit must be an integer: " + limit, e);
		}
	}

	private static String value(final Map<String, String> attributes, final String key, final String defaultValue) {
		final String value = attributes.get(key);
		return CommonUtils.isEmpty(value) ? defaultValue : value;
	}

	private static String with(final List<String> options) {
		return options.isEmpty() ? "" : " WITH " + String.join(" ", options);
	}

	private void addSettings(final List<SqlOperation> operations, final String quoted, final String original,
			final String target, final T obj) {
		final Map<String, String> before = PostgresUtils.parseRelOption(original);
		final Map<String, String> after = PostgresUtils.parseRelOption(target);
		before.keySet().stream().filter(setting -> !after.containsKey(setting)).forEach(
				setting -> add(operations, "ALTER ROLE " + quoted + " RESET " + setting(setting), SqlType.ALTER, obj));
		after.forEach((setting, value) -> {
			if (!value.equals(before.get(setting))) {
				add(operations, "ALTER ROLE " + quoted + " SET " + setting(setting) + " TO "
						+ (LIST_SETTINGS.contains(setting.toLowerCase(Locale.ROOT)) && !value.isEmpty() ? value
								: literal(value)),
						SqlType.ALTER, obj);
			}
		});
	}

	private void add(final List<SqlOperation> operations, final String sql, final SqlType type, final T obj) {
		addSql(operations, createSqlBuilder()._add(sql), type, obj);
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
