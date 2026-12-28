/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-db2.
 */
package dev.sqlapp.data.db.dialect.db2;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.db2.sql.Db2_1215SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;

/**
 * Db2 LUW 12.1.5 dialect.
 */
public class Db2_1215 extends Db2_1212 {

	private static final long serialVersionUID = 1L;

	public Db2_1215(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new Db2_1215SqlFactoryRegistry(this);
	}
}
