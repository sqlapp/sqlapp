/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.saphana.util.SapHanaSqlBuilder;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/** Column masks of tables and views. */
final class SapHanaMasks {
	private static final String SESSION_USER = "SESSION USER";

	private SapHanaMasks() {
	}

	static boolean isMasked(final Column column) {
		return column.getMaskingFunction() != null && !column.getMaskingFunction().isBlank();
	}

	static List<Column> maskedColumns(final Table table) {
		return table.getColumns().stream().filter(SapHanaMasks::isMasked).toList();
	}

	/** Whether the mask looks at the session user instead of the object owner. */
	static boolean isSessionUser(final Table table) {
		final String mode = table.getSpecifics().get("MASK_MODE");
		if (mode == null || mode.isBlank() || "DEFAULT".equalsIgnoreCase(mode))
			return false;
		if (SESSION_USER.equalsIgnoreCase(mode))
			return true;
		throw new IllegalArgumentException("Unsupported SAP HANA mask mode: " + mode);
	}

	/** Appends {@code [SESSION USER] MASK ("C" USING expression, ...)}. */
	static void appendMasks(final Table table, final List<Column> columns, final SapHanaSqlBuilder builder) {
		if (isSessionUser(table))
			builder._add(SESSION_USER)._add(" ");
		appendMaskList(columns, builder);
	}

	static void appendMaskList(final List<Column> columns, final SapHanaSqlBuilder builder) {
		builder._add("MASK (");
		for (int i = 0; i < columns.size(); i++)
			builder.comma(i > 0).name(columns.get(i)).space()._add("USING ")._add(columns.get(i).getMaskingFunction());
		builder._add(")");
	}
}
