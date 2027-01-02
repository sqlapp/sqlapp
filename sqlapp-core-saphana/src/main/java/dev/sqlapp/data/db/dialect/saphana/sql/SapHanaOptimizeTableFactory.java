/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

import dev.sqlapp.data.db.dialect.saphana.util.SapHanaSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractOptimizeTableFactory;
import dev.sqlapp.data.schemas.Table;

/** {@code MERGE DELTA} of a column table. HANA refuses it for a row table. */
public class SapHanaOptimizeTableFactory extends AbstractOptimizeTableFactory<SapHanaSqlBuilder> {
	private boolean forced;

	/** Whether the merge also runs while the delta is empty, which removes deleted rows. */
	public boolean isForced() {
		return forced;
	}

	public void setForced(boolean value) {
		forced = value;
	}

	@Override
	protected void addTableCommand(Table table, SapHanaSqlBuilder builder) {
		builder._add("MERGE DELTA OF ");
		builder.name(table, getOptions().isDecorateSchemaName());
		if (forced) {
			builder._add(" WITH PARAMETERS ('FORCED_MERGE' = 'ON')");
		}
	}
}
