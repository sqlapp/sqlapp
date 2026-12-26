/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-virtica.
 */
package dev.sqlapp.data.db.dialect.vertica.sql;

import dev.sqlapp.data.db.sql.DropTableFactory;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.AbstractSqlBuilder;

/**
 * Vertica DROP TABLE.
 */
public class VerticaDropTableFactory extends DropTableFactory {

	@Override
	protected void addDropObject(final Table table, final AbstractSqlBuilder<?> builder) {
		builder.drop().table().ifExists(getOptions().isDropIfExists()).space().name(table,
				getOptions().isDecorateSchemaName());
	}
}
