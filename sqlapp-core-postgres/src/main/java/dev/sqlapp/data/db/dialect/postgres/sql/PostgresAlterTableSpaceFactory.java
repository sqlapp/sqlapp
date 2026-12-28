/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.dialect.postgres.metadata.PostgresUtils;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.SimpleSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.TableSpace;
import dev.sqlapp.util.CommonUtils;

/**
 * ALTER TABLESPACE for the name, owner, options and comment that changed.
 * PostgreSQL cannot change the directory of a tablespace.
 */
public class PostgresAlterTableSpaceFactory extends SimpleSqlFactory<TableSpace, PostgresSqlBuilder> {
	/** The statement depends on what changed, so a single object is not enough. */
	@Override
	public List<SqlOperation> createSql(final TableSpace obj) {
		throw new UnsupportedOperationException(
				"ALTER of " + obj.getName() + " requires a difference: createSql(original.diff(target))");
	}

	@Override
	public List<SqlOperation> createDiffSql(final DbObjectDifference difference) {
		final TableSpace original = difference.getOriginal(TableSpace.class);
		final TableSpace target = difference.getTarget(TableSpace.class);
		if (!CommonUtils.isEmpty(original.getLocation()) && !CommonUtils.isEmpty(target.getLocation())
				&& !original.getLocation().equals(target.getLocation())) {
			throw new IllegalArgumentException("PostgreSQL cannot change the location of tablespace "
					+ original.getName() + " from " + original.getLocation() + " to " + target.getLocation()
					+ "; create another tablespace and move the objects");
		}
		final String name = PostgresSecuritySql.quote(target.getName());
		final List<SqlOperation> operations = new ArrayList<>();
		if (!original.getName().equals(target.getName())) {
			PostgresSecuritySql.checkNotReserved(getDialect(), "tablespace", target.getName());
			add(operations, "ALTER TABLESPACE " + PostgresSecuritySql.quote(original.getName()) + " RENAME TO " + name,
					SqlType.ALTER, target);
		}
		if (!CommonUtils.isEmpty(target.getOwnerName()) && !target.getOwnerName().equals(original.getOwnerName())) {
			add(operations,
					"ALTER TABLESPACE " + name + " OWNER TO " + PostgresSecuritySql.quote(target.getOwnerName()),
					SqlType.ALTER, target);
		}
		final Map<String, String> before = options(original);
		final Map<String, String> after = options(target);
		final List<String> reset = before.keySet().stream().filter(key -> !after.containsKey(key))
				.map(PostgresSecuritySql::quote).toList();
		if (!reset.isEmpty()) {
			add(operations, "ALTER TABLESPACE " + name + " RESET (" + String.join(", ", reset) + ")", SqlType.ALTER,
					target);
		}
		final List<String> set = after.entrySet().stream()
				.filter(entry -> !entry.getValue().equals(before.get(entry.getKey())))
				.map(entry -> PostgresSecuritySql.quote(entry.getKey()) + " = "
						+ getDialect().toStringLiteral(entry.getValue()))
				.toList();
		if (!set.isEmpty()) {
			add(operations, "ALTER TABLESPACE " + name + " SET (" + String.join(", ", set) + ")", SqlType.ALTER,
					target);
		}
		if (PostgresSecuritySql.commentChanged(original.getRemarks(), target.getRemarks())) {
			add(operations,
					"COMMENT ON TABLESPACE " + name + " IS " + (CommonUtils.isEmpty(target.getRemarks()) ? "NULL"
							: getDialect().toStringLiteral(target.getRemarks())),
					SqlType.SET_COMMENT, target);
		}
		return operations;
	}

	private static Map<String, String> options(final TableSpace tableSpace) {
		return PostgresUtils.parseRelOption(tableSpace.getSpecifics().get(PostgresCreateTableSpaceFactory.OPTIONS_KEY));
	}

	private void add(final List<SqlOperation> operations, final String sql, final SqlType type,
			final TableSpace target) {
		addSql(operations, createSqlBuilder()._add(sql), type, target);
	}
}
