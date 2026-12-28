/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.Rule;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Trigger;
import dev.sqlapp.data.schemas.View;

/**
 * DROP VIEW also drops the rules and triggers of the view. When a diff drops
 * and creates a view, those that did not change have no SQL of their own and
 * are created again here.
 */
final class PostgresRecreatedViews {

	private PostgresRecreatedViews() {
	}

	/** Adds the missing CREATE statements to the SQL of the diff. */
	static void restore(final List<SqlOperation> sql, final Iterable<Schema> targets,
			final SqlFactoryRegistry registry) {
		final List<SqlOperation> added = new ArrayList<>();
		for (final Schema schema : targets) {
			for (final Table view : schema.getViews()) {
				if (!has(sql, SqlType.DROP, view) || !has(sql, SqlType.CREATE, view)) {
					continue;
				}
				for (final Rule rule : schema.getRules()) {
					if (view.getName().equals(rule.getTableName()) && !has(sql, SqlType.CREATE, rule)) {
						added.addAll(registry.createSql(rule, SqlType.CREATE));
					}
				}
				for (final Trigger trigger : schema.getTriggers()) {
					if (view.getName().equals(trigger.getTableName()) && !has(sql, SqlType.CREATE, trigger)) {
						added.addAll(registry.createSql(trigger, SqlType.CREATE));
					}
				}
			}
		}
		sql.addAll(added);
	}

	private static boolean has(final List<SqlOperation> sql, final SqlType type, final DbCommonObject<?> object) {
		return sql.stream().filter(operation -> operation.getSqlType() == type)
				.anyMatch(operation -> same(operation.getOriginal(), object) || same(operation.getTarget(), object));
	}

	private static boolean same(final Object value, final DbCommonObject<?> object) {
		if (value instanceof View a && object instanceof View b) {
			return a.getName().equals(b.getName()) && Objects.equals(a.getSchemaName(), b.getSchemaName());
		}
		if (value instanceof Rule a && object instanceof Rule b) {
			return a.getName().equals(b.getName()) && Objects.equals(a.getSchemaName(), b.getSchemaName())
					&& Objects.equals(a.getTableName(), b.getTableName());
		}
		if (value instanceof Trigger a && object instanceof Trigger b) {
			return a.getName().equals(b.getName()) && Objects.equals(a.getSchemaName(), b.getSchemaName())
					&& Objects.equals(a.getTableName(), b.getTableName());
		}
		return false;
	}
}
