/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.sql.MySql565SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Event;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.Procedure;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.State;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Trigger;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * MySQL SQL factories for TiDB: sequences, primary key clustering,
 * {@code SHARD_ROW_ID_BITS} and {@code AUTO_RANDOM}. Creating a stored
 * function, procedure, trigger or event fails.
 */
public class TiDbSqlFactoryRegistry extends MySql565SqlFactoryRegistry {
	/**
	 * Creates the registry.
	 *
	 * @param dialect TiDB dialect
	 */
	public TiDbSqlFactoryRegistry(final Dialect dialect) {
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
		registerSqlFactory(dev.sqlapp.data.schemas.Catalog.class, SqlType.CREATE, TiDbCreateCatalogFactory.class);
		registerSqlFactory(Table.class, SqlType.CREATE, TiDbCreateTableFactory.class);
		registerSqlFactory(UniqueConstraint.class, SqlType.CREATE, TiDbCreateUniqueConstraintFactory.class);
		registerSqlFactory(Sequence.class, SqlType.CREATE, TiDbCreateSequenceFactory.class);
		registerSqlFactory(Sequence.class, SqlType.ALTER, TiDbAlterSequenceFactory.class);
		for (final Class<?> type : new Class<?>[] { Function.class, Procedure.class, Trigger.class, Event.class }) {
			registerSqlFactory(type, SqlType.CREATE, TiDbUnsupportedObjectFactory.class);
		}
	}
}
