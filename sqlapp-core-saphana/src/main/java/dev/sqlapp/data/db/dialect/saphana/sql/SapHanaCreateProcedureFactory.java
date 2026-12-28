/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

import dev.sqlapp.data.db.dialect.saphana.util.SapHanaSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateProcedureFactory;
import dev.sqlapp.data.schemas.Procedure;
import dev.sqlapp.util.CommonUtils;

/** Creates modeled SQLScript procedures or replays complete catalog DDL. */
public class SapHanaCreateProcedureFactory extends AbstractCreateProcedureFactory<SapHanaSqlBuilder> {
	@Override
	protected void addCreateObject(final Procedure procedure, final SapHanaSqlBuilder builder) {
		if (!CommonUtils.isEmpty(procedure.getDefinition())) {
			super.addCreateObject(procedure, builder);
			return;
		}
		builder.create().procedure().name(procedure, getOptions().isDecorateSchemaName())
				.arguments(procedure.getArguments());
		SapHanaRoutineBody.append(toString(procedure.getStatement()), builder);
	}
}
