/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mdb.sql;

import dev.sqlapp.data.db.dialect.mdb.util.MdbSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractUpdateFactory;
import dev.sqlapp.data.db.sql.SqlSignature;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/** Access UPDATE using ordinal Row expressions. */
public class MdbUpdateFactory extends AbstractUpdateFactory<MdbSqlBuilder> {
	@Override
	protected SqlType getSqlType() {
		return SqlType.UPDATE;
	}

	@Override
	protected void addKeyColumnsCondition(final Table table, final SqlSignature signature,
			final MdbSqlBuilder builder) {
		super.addKeyColumnsCondition(table, signature, null, builder);
		addLockVersionColumnCondition(table, builder);
	}

	@Override
	protected String getColumnParameterExpression(final Column column, final String defaultValue) {
		return MdbParameterExpression.of(column, defaultValue);
	}
}
