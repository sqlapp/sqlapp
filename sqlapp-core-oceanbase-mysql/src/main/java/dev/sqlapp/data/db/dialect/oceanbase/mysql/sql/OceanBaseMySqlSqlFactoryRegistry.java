/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.sql.MySql565SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.State;
import dev.sqlapp.data.schemas.Table;

/** MySQL SQL factories plus OceanBase MySQL-mode sequences and table storage options. */
public class OceanBaseMySqlSqlFactoryRegistry extends MySql565SqlFactoryRegistry {
	/**
	 * Creates the registry.
	 *
	 * @param dialect OceanBase MySQL-mode dialect
	 */
	public OceanBaseMySqlSqlFactoryRegistry(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllStateSqls() {
		super.initializeAllStateSqls();
		registerSqlFactory(Sequence.class, State.Modified, SqlType.ALTER);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(Sequence.class, SqlType.CREATE, OceanBaseMySqlCreateSequenceFactory.class);
		registerSqlFactory(Sequence.class, SqlType.ALTER, OceanBaseMySqlAlterSequenceFactory.class);
		registerSqlFactory(Table.class, SqlType.CREATE, OceanBaseMySqlCreateTableFactory.class);
		registerSqlFactory(Table.class, SqlType.ALTER, OceanBaseMySqlAlterTableFactory.class);
	}
}
