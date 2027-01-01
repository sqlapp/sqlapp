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
		registerSqlFactory(dev.sqlapp.data.schemas.User.class, SqlType.CREATE,
				TiDbCreateUserFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.User.class, SqlType.DROP,
				TiDbDropUserFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.UserPrivilege.class, SqlType.GRANT,
				TiDbGrantUserPrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.UserPrivilege.class, SqlType.REVOKE,
				TiDbGrantUserPrivilegeFactory.Revoke.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Role.class, SqlType.CREATE,
				dev.sqlapp.data.db.dialect.mysql.sql.MySqlCreateRoleFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Role.class, SqlType.DROP,
				dev.sqlapp.data.db.dialect.mysql.sql.MySqlDropRoleFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoleMember.class, SqlType.GRANT,
				TiDbGrantRoleMemberFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoleMember.class, SqlType.REVOKE,
				dev.sqlapp.data.db.dialect.mysql.sql.MySqlRevokeRoleMemberFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.GRANT,
				TiDbGrantObjectPrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.REVOKE,
				TiDbGrantObjectPrivilegeFactory.Revoke.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ColumnPrivilege.class, SqlType.GRANT,
				getDialect() instanceof dev.sqlapp.data.db.dialect.tidb.TiDb856
				? dev.sqlapp.data.db.dialect.mysql.sql.MySqlGrantColumnPrivilegeFactory.class
				: TiDbUnsupportedColumnPrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ColumnPrivilege.class, SqlType.REVOKE,
				getDialect() instanceof dev.sqlapp.data.db.dialect.tidb.TiDb856
				? dev.sqlapp.data.db.dialect.mysql.sql.MySqlRevokeColumnPrivilegeFactory.class
				: TiDbUnsupportedColumnPrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Catalog.class, SqlType.CREATE, TiDbCreateCatalogFactory.class);
		registerSqlFactory(Table.class, SqlType.CREATE, TiDbCreateTableFactory.class);
		registerSqlFactory(Table.class, SqlType.ALTER, TiDbAlterTableFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.CheckConstraint.class, SqlType.CREATE,
				TiDbCreateCheckConstraintFactory.class);
		registerSqlFactory(UniqueConstraint.class, SqlType.CREATE, TiDbCreateUniqueConstraintFactory.class);
		registerSqlFactory(Sequence.class, SqlType.CREATE, TiDbCreateSequenceFactory.class);
		registerSqlFactory(Sequence.class, SqlType.ALTER, TiDbAlterSequenceFactory.class);
		registerSqlFactory(Sequence.class, SqlType.SEQUENCE_NEXT_VALUES, TiDbSequenceNextValuesFactory.class);
		for (final Class<?> type : new Class<?>[] { Function.class, Procedure.class, Trigger.class, Event.class }) {
			registerSqlFactory(type, SqlType.CREATE, TiDbUnsupportedObjectFactory.class);
		}
	}
}
