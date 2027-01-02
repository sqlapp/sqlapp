/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SimpleSqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;

/** SQL factory registry for Informix-specific syntax. */
public class InformixSqlFactoryRegistry extends SimpleSqlFactoryRegistry {
	public InformixSqlFactoryRegistry(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(Table.class, SqlType.MERGE, InformixMergeFactory.class);
		registerSqlFactory(Table.class, SqlType.ANALYZE, InformixAnalyzeTableFactory.class);
		registerSqlFactory(Table.class, SqlType.LOCK, InformixLockTableFactory.class);
		registerSqlFactory(Table.class, SqlType.OPTIMIZE, InformixOptimizeTableFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Catalog.class, SqlType.ALTER, InformixAlterCatalogFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Catalog.class, SqlType.CREATE, InformixCreateCatalogFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Schema.class, SqlType.CREATE, InformixCreateSchemaFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.CREATE,
				InformixTablePrivilegeFactories.GrantTable.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.GRANT,
				InformixTablePrivilegeFactories.GrantTable.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.DROP,
				InformixTablePrivilegeFactories.RevokeTable.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.REVOKE,
				InformixTablePrivilegeFactories.RevokeTable.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ColumnPrivilege.class, SqlType.CREATE,
				InformixTablePrivilegeFactories.GrantColumn.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ColumnPrivilege.class, SqlType.GRANT,
				InformixTablePrivilegeFactories.GrantColumn.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ColumnPrivilege.class, SqlType.DROP,
				InformixTablePrivilegeFactories.RevokeColumn.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ColumnPrivilege.class, SqlType.REVOKE,
				InformixTablePrivilegeFactories.RevokeColumn.class);
		registerSqlFactory(dev.sqlapp.data.schemas.User.class, SqlType.CREATE, InformixUserFactories.Grant.class);
		registerSqlFactory(dev.sqlapp.data.schemas.User.class, SqlType.GRANT, InformixUserFactories.Grant.class);
		registerSqlFactory(dev.sqlapp.data.schemas.User.class, SqlType.DROP, InformixUserFactories.Revoke.class);
		registerSqlFactory(dev.sqlapp.data.schemas.User.class, SqlType.REVOKE, InformixUserFactories.Revoke.class);
		registerSqlFactory(dev.sqlapp.data.schemas.User.class, SqlType.ALTER, InformixUserFactories.Alter.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoutinePrivilege.class, SqlType.CREATE,
				InformixRoutinePrivilegeFactories.Grant.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoutinePrivilege.class, SqlType.GRANT,
				InformixRoutinePrivilegeFactories.Grant.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoutinePrivilege.class, SqlType.DROP,
				InformixRoutinePrivilegeFactories.Revoke.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoutinePrivilege.class, SqlType.REVOKE,
				InformixRoutinePrivilegeFactories.Revoke.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoutinePrivilege.class, SqlType.ALTER,
				InformixGrantOptionFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.ALTER,
				InformixGrantOptionFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ColumnPrivilege.class, SqlType.ALTER,
				InformixGrantOptionFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Role.class, SqlType.CREATE, InformixRoleFactories.CreateRole.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Role.class, SqlType.DROP, InformixRoleFactories.DropRole.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoleMember.class, SqlType.CREATE,
				InformixRoleFactories.GrantRole.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoleMember.class, SqlType.GRANT,
				InformixRoleFactories.GrantRole.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoleMember.class, SqlType.DROP,
				InformixRoleFactories.RevokeRole.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoleMember.class, SqlType.REVOKE,
				InformixRoleFactories.RevokeRole.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoleMember.class, SqlType.ALTER,
				InformixRoleFactories.AlterMembership.class);
		registerSqlFactory(Table.class, SqlType.CREATE, InformixCreateTableFactory.class);
		registerSqlFactory(Table.class, SqlType.ALTER, InformixAlterTableFactory.class);
		registerSqlFactory(Table.class, SqlType.CREATE_TEMPORARY, InformixCreateTemporaryTableFactory.class);
		registerSqlFactory(Table.class, SqlType.TRUNCATE_TEMPORARY, InformixTruncateTemporaryTableFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Type.class, SqlType.CREATE, InformixCreateTypeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Trigger.class, SqlType.CREATE, InformixCreateTriggerFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Function.class, SqlType.CREATE, InformixCreateFunctionFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Procedure.class, SqlType.CREATE,
				InformixCreateProcedureFactory.class);
		registerSqlFactory(Index.class, SqlType.CREATE, InformixCreateIndexFactory.class);
		registerSqlFactory(CheckConstraint.class, SqlType.CREATE, InformixCreateCheckConstraintFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.NotNullConstraint.class, SqlType.CREATE,
				InformixCreateNotNullConstraintFactory.class);
		registerSqlFactory(ForeignKeyConstraint.class, SqlType.CREATE, InformixCreateForeignKeyConstraintFactory.class);
		registerSqlFactory(Sequence.class, SqlType.CREATE, InformixCreateSequenceFactory.class);
		registerSqlFactory(Sequence.class, SqlType.SEQUENCE_NEXT_VALUES, InformixSequenceNextValuesFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Synonym.class, SqlType.CREATE, InformixCreateSynonymFactory.class);
		registerSqlFactory(UniqueConstraint.class, SqlType.CREATE, InformixCreateUniqueConstraintFactory.class);
	}
}
