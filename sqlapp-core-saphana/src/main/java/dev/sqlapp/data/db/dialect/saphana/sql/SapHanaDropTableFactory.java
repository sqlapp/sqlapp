/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.sql;

import dev.sqlapp.data.db.dialect.saphana.util.SapHanaSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDropTableFactory;
import dev.sqlapp.data.schemas.Table;

/**
 * {@code DROP TABLE} without {@code CASCADE}, which would also drop the views
 * that depend on the table. HANA has no {@code CASCADE CONSTRAINTS}.
 */
public class SapHanaDropTableFactory extends AbstractDropTableFactory<SapHanaSqlBuilder> {
	@Override
	protected void addDropObject(final Table table, final SapHanaSqlBuilder builder) {
		addDropTable(table, builder);
		builder.name(table, getOptions().isDecorateSchemaName());
	}
}
