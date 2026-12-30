/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-mariadb.
 */
package dev.sqlapp.data.db.dialect.mariadb;

import java.util.function.Supplier;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mariadb.sql.MariadbSqlFactoryRegistry;
import dev.sqlapp.data.db.dialect.mariadb.util.MariadbSqlBuilder;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.schemas.Sequence;

/**
 * MariaDB 10.3 dialect.
 */
public class Mariadb10_30 extends Mariadb10_27 {

	private static final long serialVersionUID = 1L;

	protected Mariadb10_30(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	@Override
	public boolean supportsSequence() {
		return true;
	}

	@Override
	public boolean supportsSequencePreallocation() {
		return true;
	}

	@Override
	public int getSequenceQueryBatchSize() {
		return 1000;
	}

	@Override
	public List<Object> expandSequenceValues(final Sequence sequence, final List<Object> values, final int count) {
		if (count < 0)
			throw new IllegalArgumentException("MariaDB sequence count must not be negative");
		if (values.size() != count || values.stream().anyMatch(java.util.Objects::isNull))
			throw new IllegalStateException("MariaDB sequence query did not return the requested nonnull values; values may already have been consumed");
		return values;
	}

	@Override
	public String getSequenceNextValString(String sequenceName) {
		return "NEXT VALUE FOR " + sequenceName;
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new MariadbSqlFactoryRegistry(this);
	}

	@Override
	public MariadbSqlBuilder createSqlBuilder() {
		return new MariadbSqlBuilder(this);
	}
}
