/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractRefreshMaterializedViewFactory;
import dev.sqlapp.data.schemas.MaterializedView;

public class Postgres93RefreshMaterializedViewFactory extends AbstractRefreshMaterializedViewFactory<PostgresSqlBuilder> {
	@Override
	protected void addRefreshObject(MaterializedView view, PostgresSqlBuilder builder) {
		builder.refresh().materialized().view().space().name(view, getOptions().isDecorateSchemaName());
	}
}
