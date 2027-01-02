/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.sql;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.dialect.h2.util.H2SqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateViewFactory;
import dev.sqlapp.data.schemas.View;

/** Preserve separately modeled view output columns with their query body. */
public class H2CreateViewFactory extends AbstractCreateViewFactory<H2SqlBuilder> {
	/** H2 writes the tables and views of a query as quoted "schema"."name". */
	@Override
	protected List<View> sort(final List<View> views) {
		final List<View> sorted = new ArrayList<>();
		final Set<View> visited = Collections.newSetFromMap(new IdentityHashMap<>());
		views.forEach(view -> addAfterUsedViews(view, views, visited, sorted));
		return sorted;
	}

	private static void addAfterUsedViews(final View view, final List<View> views, final Set<View> visited,
			final List<View> sorted) {
		if (!visited.add(view))
			return;
		final String query = String.join("\n", view.getStatement()) + String.join("\n", view.getDefinition());
		for (final View other : views) {
			if (other != view && query.contains(quote(other.getSchemaName()) + "." + quote(other.getName())))
				addAfterUsedViews(other, views, visited, sorted);
		}
		sorted.add(view);
	}

	private static String quote(final String name) {
		return "\"" + String.valueOf(name).replace("\"", "\"\"") + "\"";
	}

	@Override
	protected void addCreateObject(View view, H2SqlBuilder builder) {
		if (!view.getDefinition().isEmpty()) {
			builder._add(view.getDefinition());
			return;
		}
		if (view.getStatement().isEmpty())
			throw new IllegalArgumentException("H2 view requires a statement or complete CREATE definition");
		builder.create().view().ifNotExists(getOptions().isCreateIfNotExists()).name(view,
				getOptions().isDecorateSchemaName());
		if (!view.getColumns().isEmpty()) {
			builder.space()._add("(");
			for (int i = 0; i < view.getColumns().size(); i++) {
				if (i > 0)
					builder._add(",");
				builder.name(view.getColumns().get(i).getName());
			}
			builder._add(")");
		}
		builder.as().lineBreak()._add(view.getStatement());
	}
}
