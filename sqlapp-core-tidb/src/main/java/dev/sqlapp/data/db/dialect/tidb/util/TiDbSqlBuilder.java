/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.util;

import java.util.regex.Pattern;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.util.MySql565SqlBuilder;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSpatialReference;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.dialect.tidb.TiDB;
import dev.sqlapp.data.schemas.Column;

/**
 * MySQL column definitions for TiDB: INVISIBLE columns and spatial types fail,
 * and {@code AUTO_RANDOM} is added from the column specifics.
 */
public class TiDbSqlBuilder extends MySql565SqlBuilder {
	private static final long serialVersionUID = 1L;
	/** Shard bits, optionally followed by range bits. */
	private static final Pattern AUTO_RANDOM = Pattern.compile("\\d{1,2}(?:\\s*,\\s*\\d{1,2})?");

	/**
	 * Creates the builder.
	 *
	 * @param dialect TiDB dialect
	 */
	public TiDbSqlBuilder(final Dialect dialect) {
		super(dialect);
	}

	@Override
	public TiDbSqlBuilder clone() {
		return (TiDbSqlBuilder) super.clone();
	}

	@Override
	public MySqlSqlBuilder definition(final Column column, final boolean withRemarks) {
		require(column);
		super.definition(column, withRemarks);
		autoRandom(column);
		return instance();
	}

	@Override
	public MySqlSqlBuilder definitionForAlterColumn(final Column column) {
		require(column);
		super.definitionForAlterColumn(column);
		autoRandom(column);
		return instance();
	}

	private void autoRandom(final Column column) {
		final String bits = autoRandomBits(column);
		if (bits != null) {
			space()._add("AUTO_RANDOM(")._add(bits)._add(")");
		}
	}

	/**
	 * @param column column
	 * @return the validated AUTO_RANDOM arguments, or {@code null} without them
	 */
	public static String autoRandomBits(final Column column) {
		final String bits = column.getSpecifics().get(TiDB.AUTO_RANDOM);
		if (bits == null) {
			return null;
		}
		if (!AUTO_RANDOM.matcher(bits.trim()).matches()) {
			throw new IllegalArgumentException(
					"Invalid TiDB " + TiDB.AUTO_RANDOM + " '" + bits + "' of column " + column.getName()
							+ "; expected shard bits, optionally followed by range bits, such as 5 or 5, 54");
		}
		if (column.isIdentity() || column.getDataType() != DataType.BIGINT) {
			throw new IllegalArgumentException(
					"TiDB AUTO_RANDOM requires a BIGINT column without AUTO_INCREMENT: " + column.getName());
		}
		return bits.trim().replaceAll("\\s*,\\s*", ", ");
	}

	private static void require(final Column column) {
		if (column.isHidden()) {
			throw new IllegalArgumentException("TiDB has no INVISIBLE columns: " + column.getName());
		}
		String type = column.getDataTypeName();
		if (type == null && column.getDataType() != null) {
			type = column.getDataType().getTypeName();
		}
		if (column.getDataType() == DataType.GEOMETRY || MySqlSpatialReference.isSpatialType(type)) {
			throw new IllegalArgumentException("TiDB has no spatial types: " + column.getName());
		}
	}
}
