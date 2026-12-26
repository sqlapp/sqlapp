/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

import java.math.BigInteger;
import java.util.List;

import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.StandardAlterSequenceFactory;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Sequence;

/**
 * TiDB {@code ALTER SEQUENCE}; the next value changes with
 * {@code RESTART WITH}.
 */
public class TiDbAlterSequenceFactory extends StandardAlterSequenceFactory<MySqlSqlBuilder> {
	/** TiDB caches 1000 values when neither CACHE nor NOCACHE is given. */
	private static final int DEFAULT_CACHE_SIZE = 1000;

	@Override
	public List<SqlOperation> createDiffSql(final DbObjectDifference difference) {
		if (difference.getTarget() instanceof Sequence target) {
			TiDbSequences.require(target);
		}
		return super.createDiffSql(difference);
	}

	@Override
	protected void addCycle(final Sequence sequence, final MySqlSqlBuilder builder) {
		builder.space()._add(sequence.isCycle() ? "CYCLE" : "NOCYCLE");
	}

	@Override
	protected void addCache(final Sequence sequence, final MySqlSqlBuilder builder) {
		final int size = sequence.getCacheSize() == null ? DEFAULT_CACHE_SIZE : TiDbSequences.cache(sequence);
		if (size == 0) {
			builder.space()._add("NOCACHE");
		} else {
			builder.space()._add("CACHE ")._add(size);
		}
	}

	@Override
	protected void addRestart(final Sequence sequence, final BigInteger next, final MySqlSqlBuilder builder) {
		TiDbSequences.requireBigint(sequence, "nextValue", next);
		super.addRestart(sequence, next, builder);
	}
}
