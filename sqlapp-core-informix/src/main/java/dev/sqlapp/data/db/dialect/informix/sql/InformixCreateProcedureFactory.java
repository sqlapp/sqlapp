/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.sql;

import dev.sqlapp.data.db.sql.AbstractCreateProcedureFactory;
import dev.sqlapp.data.db.dialect.informix.util.InformixSqlBuilder;
import dev.sqlapp.data.schemas.Procedure;

/**
 * Reuses complete catalog CREATE text rather than synthesizing SPL from partial
 * arguments.
 */
public class InformixCreateProcedureFactory extends AbstractCreateProcedureFactory<InformixSqlBuilder> {
	@Override
	protected void addCreateObject(final Procedure procedure, final InformixSqlBuilder builder) {
		if (procedure.getDefinition().isEmpty() || procedure.getDefinition().stream().allMatch(String::isBlank))
			throw new IllegalArgumentException(
					"Complete Informix CREATE PROCEDURE definition is required: " + procedure.getName());
		super.addCreateObject(procedure, builder);
	}

	@Override
	protected void addOtherDefinitions(final Procedure procedure,
			final java.util.List<dev.sqlapp.data.db.sql.SqlOperation> result) {
		for (String sql : InformixRoutineAlterSql
				.split(procedure.getSpecifics().get(dev.sqlapp.data.db.dialect.informix.Informix.ROUTINE_ALTER)))
			addSql(result, createSqlBuilder()._add(sql), dev.sqlapp.data.db.sql.SqlType.ALTER, procedure);
	}
}
