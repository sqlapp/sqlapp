/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.sql;

import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateSequenceFactory;
import dev.sqlapp.data.schemas.Sequence;

/**
 * OceanBase MySQL-mode {@code CREATE SEQUENCE}, with Oracle-style clauses.
 * <p>
 * The catalog keeps no start value, so a read sequence is created at its next
 * value ({@code lastValue}), as for Oracle. There is no {@code AS type} clause:
 * values are BIGINT, and values outside BIGINT fail instead of being clamped.
 */
public class OceanBaseMySqlCreateSequenceFactory extends AbstractCreateSequenceFactory<MySqlSqlBuilder> {
	/** Creates the factory. */
	public OceanBaseMySqlCreateSequenceFactory() {
	}
	@Override
	protected void addCreateObject(final Sequence obj, final MySqlSqlBuilder builder) {
		OceanBaseMySqlSequences.requireBigint(obj);
		if (obj.getLastValue() == null) {
			super.addCreateObject(obj, builder);
			return;
		}
		final Sequence next = obj.clone();
		next.setStartValue(obj.getLastValue());
		super.addCreateObject(next, builder);
	}

	@Override
	protected boolean appliesNextValueInCreate() {
		return true;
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
		final Integer size = OceanBaseMySqlSequences.cache(obj);
		if (size == 0)
			builder.space()._add("NOCACHE");
		else
			builder.space()._add("CACHE ")._add(size);
	}

	@Override
	protected void addOptions(final Sequence obj, final MySqlSqlBuilder builder) {
		if (obj.isOrder())
			builder.space()._add("ORDER");
	}
}
