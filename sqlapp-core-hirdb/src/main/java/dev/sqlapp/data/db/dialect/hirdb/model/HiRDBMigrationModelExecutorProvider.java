/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package dev.sqlapp.data.db.dialect.hirdb.model;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.hirdb.HiRDB;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

/** HiRDB V10 model execution provider. */
public final class HiRDBMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	/** Creates the service provider. */
	public HiRDBMigrationModelExecutorProvider() {
	}

	@Override
	public boolean supports(final Dialect dialect) {
		return dialect instanceof HiRDB && "HiRDB".equalsIgnoreCase(dialect.getProductName());
	}

	@Override
	public MigrationModelExecutor create(final Dialect dialect) {
		if (!supports(dialect))
			throw new IllegalArgumentException("Not a HiRDB dialect: " + dialect.getProductName());
		return new HiRDBMigrationModelExecutor(dialect);
	}
}
