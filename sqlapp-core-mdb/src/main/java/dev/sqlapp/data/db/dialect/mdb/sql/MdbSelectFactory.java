/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mdb.sql;

import dev.sqlapp.data.db.dialect.mdb.util.MdbSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractSelectFactory;
import dev.sqlapp.data.schemas.Column;

/** Access key SELECT using ordinal Row expressions. */
public class MdbSelectFactory extends AbstractSelectFactory<MdbSqlBuilder> {
	@Override
	protected String getColumnParameterExpression(final Column column, final String defaultValue) {
		return MdbParameterExpression.of(column, defaultValue);
	}
}
