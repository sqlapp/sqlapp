/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-oracle.
 */
package dev.sqlapp.data.db.dialect.oracle;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.oracle.sql.Oracle19cSqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;

/**
 * Oracle Database 19c dialect.
 */
public class Oracle19c extends Oracle18c {

	private static final long serialVersionUID = 1L;

	protected Oracle19c(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	protected Oracle19c(final Supplier<Dialect> nextVersionDialectSupplier, final OracleMaxStringSize maxStringSize) {
		super(nextVersionDialectSupplier, maxStringSize);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new Oracle19cSqlFactoryRegistry(this);
	}
}
