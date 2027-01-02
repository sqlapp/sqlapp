/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

import dev.sqlapp.data.db.dialect.saphana.util.SapHanaSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractAnalyzeTableFactory;
import dev.sqlapp.data.schemas.Table;

/**
 * Refreshes the existing data statistics objects of a table. SAP HANA creates
 * none by itself, and rejects a table without any (error 1089). Create them once
 * with {@link SapHanaCreateStatisticsFactory}.
 */
public class SapHanaAnalyzeTableFactory extends AbstractAnalyzeTableFactory<SapHanaSqlBuilder> {
	@Override
	protected void addAnalyzeTable(Table table, SapHanaSqlBuilder builder) {
		if (table == null || table.getName() == null || table.getName().isBlank()) {
			throw new IllegalArgumentException("REFRESH STATISTICS requires a table name.");
		}
		builder._add("REFRESH STATISTICS ON ");
		builder.name(table, getOptions().isDecorateSchemaName());
	}
}
