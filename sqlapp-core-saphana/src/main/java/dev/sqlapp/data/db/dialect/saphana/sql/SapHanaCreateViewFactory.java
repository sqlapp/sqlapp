/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

import dev.sqlapp.data.db.dialect.saphana.util.SapHanaSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateViewFactory;
import dev.sqlapp.data.schemas.View;
import dev.sqlapp.util.CommonUtils;

/** Creates a view from a complete DDL or from its query, columns and masks. */
public class SapHanaCreateViewFactory extends AbstractCreateViewFactory<SapHanaSqlBuilder> {
	@Override
	protected void addCreateObject(final View view, final SapHanaSqlBuilder builder) {
		if (!CommonUtils.isEmpty(view.getDefinition())) {
			builder._add(view.getDefinition());
			return;
		}
		if (CommonUtils.isEmpty(view.getStatement()))
			throw new IllegalArgumentException("SAP HANA view requires a query or a complete CREATE: " + view.getName());
		if (isTrue(view, "HAS_PARAMETERS"))
			throw new IllegalArgumentException(
					"SAP HANA view with parameters requires a complete CREATE in its definition: " + view.getName());
		createObject(view, builder);
		builder.name(view, getOptions().isDecorateSchemaName());
		if (!view.getColumns().isEmpty()) {
			builder.space()._add("(");
			for (int i = 0; i < view.getColumns().size(); i++)
				builder.comma(i > 0).name(view.getColumns().get(i));
			builder._add(")");
		}
		builder.lineBreak().as().lineBreak()._add(view.getStatement());
		final var masked = SapHanaMasks.maskedColumns(view);
		final boolean privilegeCheck = isTrue(view, "HAS_STRUCTURED_PRIVILEGE_CHECK");
		// SAP HANA accepts only one of these clauses
		if (!masked.isEmpty() && privilegeCheck)
			throw new IllegalArgumentException(
					"SAP HANA view cannot have both masks and a structured privilege check: " + view.getName());
		if (!masked.isEmpty()) {
			builder.lineBreak()._add("WITH ");
			SapHanaMasks.appendMasks(view, masked, builder);
		} else if (privilegeCheck) {
			builder.lineBreak()._add("WITH STRUCTURED PRIVILEGE CHECK");
		} else if (isTrue(view, "IS_READ_ONLY")) {
			builder.lineBreak()._add("WITH READ ONLY");
		}
	}

	private static boolean isTrue(final View view, final String key) {
		return "TRUE".equalsIgnoreCase(view.getSpecifics().get(key));
	}
}
