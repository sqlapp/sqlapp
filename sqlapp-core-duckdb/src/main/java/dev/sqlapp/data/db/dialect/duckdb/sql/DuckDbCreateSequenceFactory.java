/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-duckdb.
 */
package dev.sqlapp.data.db.dialect.duckdb.sql;

import dev.sqlapp.data.db.dialect.duckdb.util.DuckDbSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateSequenceFactory;
import dev.sqlapp.data.schemas.Sequence;

/**
 * CREATE SEQUENCE for DuckDB. DuckDB sequences are always BIGINT and have no
 * cache or ordering option; those model properties are not emitted.
 */
public class DuckDbCreateSequenceFactory extends AbstractCreateSequenceFactory<DuckDbSqlBuilder> {

	/**
	 * DuckDB cannot restart a sequence, so it is created at its next value
	 * ({@code lastValue}) directly.
	 */
	@Override
	protected void addCreateObject(final Sequence obj, final DuckDbSqlBuilder builder) {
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
	protected void addIfNotExists(final Sequence obj, final DuckDbSqlBuilder builder) {
		builder.ifNotExists(getOptions().isCreateIfNotExists());
	}

	@Override
	protected void addDataType(final Sequence obj, final DuckDbSqlBuilder builder) {
	}

	@Override
	protected void addCache(final Sequence obj, final DuckDbSqlBuilder builder) {
	}

	@Override
	protected void addOrder(final Sequence obj, final DuckDbSqlBuilder builder) {
	}
}
