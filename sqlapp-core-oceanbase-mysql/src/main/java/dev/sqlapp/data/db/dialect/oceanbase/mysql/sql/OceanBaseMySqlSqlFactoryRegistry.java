/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.sql;

import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.sql.MySql565SqlFactoryRegistry;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.dialect.oceanbase.mysql.OceanBaseMySql43;
import dev.sqlapp.data.db.sql.AbstractSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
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
		if (!(getDialect() instanceof OceanBaseMySql43)) {
			registerSqlFactory(Table.class, SqlType.CREATE_TEMPORARY, OceanBaseMySql42TemporaryTableFactory.class);
			registerSqlFactory(Table.class, SqlType.TRUNCATE_TEMPORARY, OceanBaseMySql42TemporaryTableFactory.class);
		}
	}

	/** Rejects temporary table DDL on OceanBase 4.2, which lacks MySQL-compatible temporary tables. */
	public static final class OceanBaseMySql42TemporaryTableFactory extends AbstractSqlFactory<Table, MySqlSqlBuilder> {
		/** Creates the factory. */
		public OceanBaseMySql42TemporaryTableFactory() {
		}

		@Override
		public List<SqlOperation> createSql(final Table table) {
			throw new IllegalArgumentException(
					"OceanBase 4.2 has no MySQL-compatible temporary tables; OceanBase 4.3 or later is required: "
							+ (table == null ? "" : table.getName()));
		}
	}
}
