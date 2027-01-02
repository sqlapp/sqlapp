/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.sql;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres150MergeFactory;
import dev.sqlapp.data.schemas.Column;

/** {@code MERGE} of openGauss, which takes its source row from a SELECT and not from VALUES. */
public class OpenGaussMergeFactory extends Postgres150MergeFactory {
	@Override
	protected boolean usesValuesSource() {
		return false;
	}

	/**
	 * In a MySQL-compatible database a cast to DECIMAL or to a time type without
	 * precision drops the fraction, so these types keep the one of the column.
	 */
	@Override
	protected String getSourceValueType(final Column column) {
		final DataType type = column.getDataType();
		if (type == DataType.DECIMAL || type == DataType.NUMERIC || type != null && type.isDateTime()) {
			final String definition = getColumnType(column);
			if (definition != null) {
				return definition;
			}
		}
		return super.getSourceValueType(column);
	}
}
