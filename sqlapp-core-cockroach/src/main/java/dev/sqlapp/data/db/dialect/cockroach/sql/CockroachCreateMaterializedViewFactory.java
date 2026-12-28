/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres93CreateMaterializedViewFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.MaterializedView;

public class CockroachCreateMaterializedViewFactory extends Postgres93CreateMaterializedViewFactory {
	@Override
	protected void addOtherDefinitions(MaterializedView view, List<SqlOperation> operations) {
		if (view.getOwnerName() == null && view.getSpecifics().get("COCKROACH_OWNER") != null) {
			var compatible = (MaterializedView) view.clone();
			compatible.setOwnerName(view.getSpecifics().get("COCKROACH_OWNER"));
			super.addOtherDefinitions(compatible, operations);
		} else {
			super.addOtherDefinitions(view, operations);
		}
	}

	@Override
	protected void addCreateObject(MaterializedView view, PostgresSqlBuilder builder) {
		if (view.getRemarks() != null)
			throw new UnsupportedOperationException("CockroachDB 24.3 materialized view comments cannot be recreated");
		if (view.getTableSpaceName() != null)
			throw new UnsupportedOperationException("CockroachDB materialized views do not support TABLESPACE");
		if (view.getColumns().stream().anyMatch(column -> column.getRemarks() != null))
			throw new UnsupportedOperationException(
					"CockroachDB 24.3 materialized view column comments cannot be recreated");
		super.addCreateObject(view, builder);
	}
}
