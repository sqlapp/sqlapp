/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateSequenceFactory;
import dev.sqlapp.data.schemas.Sequence;

/**
 * TiDB {@code CREATE SEQUENCE}. TiDB sequences are BIGINT and have no
 * {@code AS type} clause, so another data type fails. A {@code nextValue} is
 * applied with {@code ALTER SEQUENCE ... RESTART WITH}.
 */
public class TiDbCreateSequenceFactory extends AbstractCreateSequenceFactory<MySqlSqlBuilder> {
	@Override
	protected void addCreateObject(final Sequence obj, final MySqlSqlBuilder builder) {
		TiDbSequences.require(obj);
		super.addCreateObject(obj, builder);
	}

	@Override
	protected void addIfNotExists(final Sequence obj, final MySqlSqlBuilder builder) {
		builder.ifNotExists(getOptions().isCreateIfNotExists());
	}

	@Override
	protected void addDataType(final Sequence obj, final MySqlSqlBuilder builder) {
	}

	@Override
	protected void addCycle(final Sequence obj, final MySqlSqlBuilder builder) {
		builder.space()._add(obj.isCycle() ? "CYCLE" : "NOCYCLE");
	}

	@Override
	protected void addCache(final Sequence obj, final MySqlSqlBuilder builder) {
		if (obj.getCacheSize() == null) {
			return;
		}
		final int size = TiDbSequences.cache(obj);
		if (size == 0) {
			builder.space()._add("NOCACHE");
		} else {
			builder.space()._add("CACHE ")._add(size);
		}
	}

	@Override
	protected void addOptions(final Sequence obj, final MySqlSqlBuilder builder) {
		if (obj.getRemarks() != null) {
			builder.space()._add("COMMENT ").sqlChar(obj.getRemarks());
		}
	}

	/** @return whether the type is one TiDB stores, BIGINT */
	static boolean isBigint(final Sequence sequence) {
		return sequence.getDataType() == null || sequence.getDataType() == DataType.BIGINT;
	}
}
