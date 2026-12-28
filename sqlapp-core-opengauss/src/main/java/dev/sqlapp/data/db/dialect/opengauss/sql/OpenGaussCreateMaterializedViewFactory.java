/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.sql;

import java.util.stream.Collectors;

import dev.sqlapp.data.db.dialect.opengauss.metadata.OpenGaussMaterializedViewReader;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres93CreateMaterializedViewFactory;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.schemas.MaterializedView;

/**
 * openGauss CREATE MATERIALIZED VIEW, with {@code INCREMENTAL} when
 * {@link OpenGaussMaterializedViewReader#INCREMENTAL_SPECIFIC} is {@code true}.
 */
public class OpenGaussCreateMaterializedViewFactory extends Postgres93CreateMaterializedViewFactory {
	@Override
	protected void addCreateObject(final MaterializedView view, final PostgresSqlBuilder builder) {
		if (!view.getDefinition().isEmpty()) {
			builder._add(view.getDefinition());
			return;
		}
		if (view.getStatement().isEmpty() || String.join("\n", view.getStatement()).isBlank()) {
			throw new IllegalArgumentException("Materialized view requires a query or CREATE definition");
		}
		builder.create();
		if (isIncremental(view)) {
			builder._add(" INCREMENTAL");
		}
		builder.materialized().view().space().name(view, getOptions().isDecorateSchemaName());
		final String aliases = view.getColumns().stream().filter(column -> !column.isHidden())
				.map(column -> "\"" + column.getName().replace("\"", "\"\"") + "\"")
				.collect(Collectors.joining(", "));
		if (!aliases.isEmpty()) {
			builder._add(" (")._add(aliases)._add(")");
		}
		if (view.getTableSpaceName() != null) {
			builder._add(" TABLESPACE ").name(view.getTableSpaceName());
		}
		builder.lineBreak().as().lineBreak()._add(view.getStatement());
	}

	static boolean isIncremental(final MaterializedView view) {
		final String value = view.getSpecifics().get(OpenGaussMaterializedViewReader.INCREMENTAL_SPECIFIC);
		if (value == null || "false".equalsIgnoreCase(value)) {
			return false;
		}
		if ("true".equalsIgnoreCase(value)) {
			return true;
		}
		throw new IllegalArgumentException("Invalid " + OpenGaussMaterializedViewReader.INCREMENTAL_SPECIFIC + " of "
				+ view.getName() + ": " + value + ". Expected true or false.");
	}
}
