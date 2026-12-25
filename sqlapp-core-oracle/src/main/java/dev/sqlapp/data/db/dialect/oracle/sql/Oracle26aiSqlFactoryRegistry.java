/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.View;

public class Oracle26aiSqlFactoryRegistry extends Oracle23aiSqlFactoryRegistry {
	public Oracle26aiSqlFactoryRegistry(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(View.class, SqlType.CREATE, Oracle26aiCreateViewFactory.class);
	}
}
