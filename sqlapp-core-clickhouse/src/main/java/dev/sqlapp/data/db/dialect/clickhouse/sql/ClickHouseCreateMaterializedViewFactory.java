/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.sql;

import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateNamedObjectFactory;
import dev.sqlapp.data.schemas.MaterializedView;

/**
 * Materialized view engines, TO targets and refresh clauses require complete
 * native DDL.
 */
public class ClickHouseCreateMaterializedViewFactory extends AbstractCreateNamedObjectFactory<MaterializedView, ClickHouseSqlBuilder> {
	@Override
	protected void addCreateObject(MaterializedView view, ClickHouseSqlBuilder builder) {
		if (view.getDefinition() == null || view.getDefinition().isEmpty())
			throw new IllegalArgumentException(
					"ClickHouse materialized view requires complete CREATE definition: " + view.getName());
		builder._add(String.join(System.lineSeparator(), view.getDefinition()));
	}
}
