/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-mariadb.
 */
package dev.sqlapp.data.db.dialect.mariadb.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.sql.MySqlSqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * MariaDB SQL factory registry.
 */
public class MariadbSqlFactoryRegistry extends MySqlSqlFactoryRegistry {

	public MariadbSqlFactoryRegistry(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(Table.class, SqlType.CREATE, MariadbCreateTableFactory.class);
		registerSqlFactory(UniqueConstraint.class, SqlType.CREATE, MariadbCreateUniqueConstraintFactory.class);
		registerSqlFactory(Sequence.class, SqlType.CREATE, MariadbCreateSequenceFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Procedure.class, SqlType.CREATE,
				MariadbCreateProcedureFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Function.class, SqlType.CREATE, MariadbCreateFunctionFactory.class);
	}
}
