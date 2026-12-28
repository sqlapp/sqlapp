/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-oracle.
 */
package dev.sqlapp.data.db.dialect.oracle.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Function;

public class Oracle21cSqlFactoryRegistry extends Oracle19cSqlFactoryRegistry {

	public Oracle21cSqlFactoryRegistry(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(Function.class, SqlType.CREATE, Oracle21cCreateFunctionFactory.class);
	}
}
