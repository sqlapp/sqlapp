/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.sql;

import static dev.sqlapp.util.CommonUtils.isEmpty;

import java.util.List;
import java.util.Locale;

import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.data.db.sql.AbstractCreateMaterializedViewFactory;
import dev.sqlapp.data.schemas.MaterializedView;

/**
 * OceanBase 4.3+ MySQL-mode {@code CREATE MATERIALIZED VIEW}.
 */
public class OceanBaseMySqlCreateMaterializedViewFactory extends AbstractCreateMaterializedViewFactory<MySqlSqlBuilder> {
	private static final List<String> REFRESH_METHODS = List.of("FAST", "COMPLETE", "FORCE", "NEVER");
	private static final List<String> REFRESH_MODES = List.of("DEMAND", "NEVER");

	/** Creates the factory. */
	public OceanBaseMySqlCreateMaterializedViewFactory() {
	}

	@Override
	protected void addCreateObject(final MaterializedView obj, final MySqlSqlBuilder builder) {
		if (!(getDialect() instanceof OceanBaseMySql43)) {
			throw new IllegalArgumentException(
					"OceanBase 4.2 does not support materialized views; OceanBase 4.3 or later is required: "
							+ obj.getName());
		}
		if (!isEmpty(obj.getDefinition())) {
			builder._add(obj.getDefinition());
			return;
		}
		if (isEmpty(obj.getStatement())) {
			throw new IllegalArgumentException("Materialized view query is required: " + obj.getName());
		}
		builder.create().materialized().view();
		builder.name(obj, getOptions().isDecorateSchemaName());
		addRefreshOptions(obj, builder);
		builder.lineBreak().as();
		builder.lineBreak()._add(obj.getStatement());
	}

	private static void addRefreshOptions(final MaterializedView obj, final MySqlSqlBuilder builder) {
		final String method = option(obj, "REFRESH_METHOD", REFRESH_METHODS);
		final String mode = option(obj, "REFRESH_MODE", REFRESH_MODES);
		final String rewrite = option(obj, "REWRITE_ENABLED", List.of("Y", "N"));
		final boolean never = "NEVER".equals(method) || "NEVER".equals(mode);
		if (never) {
			builder.lineBreak()._add("NEVER REFRESH");
		} else if (method != null || mode != null) {
			builder.lineBreak().refresh();
			if (method != null) {
				builder.space()._add(method);
			}
			if (mode != null) {
				builder.space().on().space()._add(mode);
			}
		}
		if ("Y".equals(rewrite)) {
			builder.lineBreak()._add("ENABLE QUERY REWRITE");
		}
	}

	private static String option(final MaterializedView obj, final String key, final List<String> allowed) {
		final String value = obj.getSpecifics().get(key);
		if (value == null || value.isBlank()) {
			return null;
		}
		final String normalized = value.trim().toUpperCase(Locale.ROOT);
		if (!allowed.contains(normalized)) {
			throw new IllegalArgumentException("Invalid OceanBase materialized view " + key + ": " + value);
		}
		return normalized;
	}
}
