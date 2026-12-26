/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.sql;

import java.math.BigInteger;
import java.util.List;

import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.StandardAlterSequenceFactory;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.Sequence;

/**
 * OceanBase MySQL-mode {@code ALTER SEQUENCE}, with Oracle-style clauses. The
 * next value changes in place with {@code RESTART START WITH}.
 */
public class OceanBaseMySqlAlterSequenceFactory extends StandardAlterSequenceFactory<MySqlSqlBuilder> {
	/** Creates the factory. */
	public OceanBaseMySqlAlterSequenceFactory() {
	}
	/** OceanBase caches 20 values when neither CACHE nor NOCACHE is given. */
	private static final int DEFAULT_CACHE_SIZE = 20;

	@Override
	public List<SqlOperation> createDiffSql(final DbObjectDifference difference) {
		if (difference.getTarget() instanceof Sequence target)
			OceanBaseMySqlSequences.requireBigint(target);
		return super.createDiffSql(difference);
	}

	@Override
	protected void addMinValue(final Sequence sequence, final MySqlSqlBuilder builder) {
		if (sequence.getMinValue() == null)
			builder.space()._add("NOMINVALUE");
		else
			super.addMinValue(sequence, builder);
	}

	@Override
	protected void addMaxValue(final Sequence sequence, final MySqlSqlBuilder builder) {
		if (sequence.getMaxValue() == null)
			builder.space()._add("NOMAXVALUE");
		else
			super.addMaxValue(sequence, builder);
	}

	@Override
	protected void addCycle(final Sequence sequence, final MySqlSqlBuilder builder) {
		builder.space()._add(sequence.isCycle() ? "CYCLE" : "NOCYCLE");
	}

	@Override
	protected void addCache(final Sequence sequence, final MySqlSqlBuilder builder) {
		final Integer size = OceanBaseMySqlSequences.cache(sequence);
		final int effective = size == null ? DEFAULT_CACHE_SIZE : size;
		if (effective == 0)
			builder.space()._add("NOCACHE");
		else
			builder.space()._add("CACHE ")._add(effective);
	}

	@Override
	protected boolean isOrderAlterable() {
		return true;
	}

	@Override
	protected void addOrder(final Sequence sequence, final MySqlSqlBuilder builder) {
		builder.space()._add(sequence.isOrder() ? "ORDER" : "NOORDER");
	}

	@Override
	protected void addRestart(final Sequence sequence, final BigInteger next, final MySqlSqlBuilder builder) {
		OceanBaseMySqlSequences.requireBigint(sequence, "nextValue", next);
		builder.space()._add("RESTART START WITH ")._add(next);
	}
}
