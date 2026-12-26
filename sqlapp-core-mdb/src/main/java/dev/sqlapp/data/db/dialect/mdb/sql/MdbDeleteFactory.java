/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mdb.sql;

import dev.sqlapp.data.db.dialect.mdb.util.MdbSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractDeleteTableFactory;
import dev.sqlapp.data.db.sql.SqlSignature;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/** Access DELETE using ordinal Row expressions. */
public class MdbDeleteFactory extends AbstractDeleteTableFactory<MdbSqlBuilder> {
	@Override
	protected SqlType getSqlType() {
		return SqlType.DELETE;
	}

	@Override
	protected boolean addWhereBeforeConditions() {
		return false;
	}

	@Override
	protected void addDeleteConditionColumns(final Table table, final SqlSignature signature,
			final MdbSqlBuilder builder) {
		addKeyColumnsCondition(table, signature, builder);
		addLockVersionColumnCondition(table, builder);
	}

	@Override
	protected String getColumnParameterExpression(final Column column, final String defaultValue) {
		return MdbParameterExpression.of(column, defaultValue);
	}
}
