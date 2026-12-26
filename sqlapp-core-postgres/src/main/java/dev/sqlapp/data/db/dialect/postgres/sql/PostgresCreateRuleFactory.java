/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateNamedObjectFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Rule;
import dev.sqlapp.util.CommonUtils;

/**
 * CREATE RULE from the complete statement the reader keeps in
 * {@code definition}, followed by its comment and its enabled state.
 */
public class PostgresCreateRuleFactory extends AbstractCreateNamedObjectFactory<Rule, PostgresSqlBuilder> {

	/**
	 * Specifics key of {@code pg_rewrite.ev_enabled}; absent for the default
	 * {@code O} (enabled).
	 */
	public static final String ENABLED_KEY = "postgres.ruleEnabled";

	@Override
	protected void addCreateObject(final Rule obj, final PostgresSqlBuilder builder) {
		String definition = toString(obj.getDefinition());
		if (definition == null || definition.isBlank()) {
			throw new IllegalArgumentException(
					"CREATE RULE requires the complete statement in definition: " + obj.getName());
		}
		definition = definition.strip();
		if (definition.endsWith(";")) {
			definition = definition.substring(0, definition.length() - 1).stripTrailing();
		}
		builder._add(definition);
	}

	@Override
	protected void addOtherDefinitions(final Rule obj, final List<SqlOperation> sqlList) {
		final String state = obj.getSpecifics().get(ENABLED_KEY);
		if (state != null && !"O".equals(state)) {
			final String action = switch (state) {
			case "D" -> "DISABLE RULE ";
			case "R" -> "ENABLE REPLICA RULE ";
			case "A" -> "ENABLE ALWAYS RULE ";
			default -> throw new IllegalArgumentException(
					"Rule " + obj.getName() + ": " + ENABLED_KEY + " must be O, D, R or A: " + state);
			};
			final PostgresSqlBuilder builder = createSqlBuilder();
			builder._add("ALTER TABLE ")._add(table(obj, getOptions().isDecorateSchemaName()))._add(" ")._add(action)
					._add(PostgresSecuritySql.quote(obj.getName()));
			addSql(sqlList, builder, SqlType.ALTER, obj);
		}
		if (!CommonUtils.isEmpty(obj.getRemarks())) {
			final PostgresSqlBuilder builder = createSqlBuilder();
			builder._add("COMMENT ON RULE ")._add(PostgresSecuritySql.quote(obj.getName()))._add(" ON ")
					._add(table(obj, getOptions().isDecorateSchemaName()))._add(" IS ")
					._add(getDialect().toStringLiteral(obj.getRemarks()));
			addSql(sqlList, builder, SqlType.SET_COMMENT, obj);
		}
	}

	/** The table or view of the rule, in the schema of the rule. */
	static String table(final Rule obj, final boolean withSchema) {
		final String table = PostgresSecuritySql.require(obj.getTableName(),
				"A PostgreSQL rule requires tableName: " + obj.getName());
		return (withSchema && !CommonUtils.isEmpty(obj.getSchemaName())
				? PostgresSecuritySql.quote(obj.getSchemaName()) + "."
				: "") + PostgresSecuritySql.quote(table);
	}
}
