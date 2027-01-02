/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-saphana.
 *
 * sqlapp-core-saphana is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-saphana is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-saphana.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.saphana.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SimpleSqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.Procedure;
import dev.sqlapp.data.schemas.Trigger;
import dev.sqlapp.data.schemas.Synonym;
import dev.sqlapp.data.schemas.PublicSynonym;

public class SapHanaSqlFactoryRegistry extends SimpleSqlFactoryRegistry {

	public SapHanaSqlFactoryRegistry(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(dev.sqlapp.data.schemas.Role.class, SqlType.CREATE, SapHanaCreateRoleFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Role.class, SqlType.DROP, SapHanaDropRoleFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.UserPrivilege.class, SqlType.GRANT,
				SapHanaGrantSystemPrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.UserPrivilege.class, SqlType.REVOKE,
				SapHanaRevokeSystemPrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RolePrivilege.class, SqlType.GRANT,
				SapHanaGrantSystemPrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RolePrivilege.class, SqlType.REVOKE,
				SapHanaRevokeSystemPrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ColumnPrivilege.class, SqlType.GRANT,
				SapHanaColumnPrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ColumnPrivilege.class, SqlType.REVOKE,
				SapHanaColumnPrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.User.class, SqlType.CREATE, SapHanaCreateUserFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.User.class, SqlType.ALTER, SapHanaAlterUserFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.User.class, SqlType.DROP, SapHanaDropUserFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoleMember.class, SqlType.GRANT,
				SapHanaGrantRoleMemberFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoleMember.class, SqlType.REVOKE,
				SapHanaRevokeRoleMemberFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.GRANT,
				SapHanaGrantObjectPrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.REVOKE,
				SapHanaRevokeObjectPrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoutinePrivilege.class, SqlType.GRANT,
				SapHanaGrantRoutinePrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoutinePrivilege.class, SqlType.REVOKE,
				SapHanaRevokeRoutinePrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Type.class, SqlType.CREATE, SapHanaCreateTypeFactory.class);
		registerSqlFactory(Function.class, SqlType.CREATE, SapHanaCreateFunctionFactory.class);
		registerSqlFactory(Procedure.class, SqlType.CREATE, SapHanaCreateProcedureFactory.class);
		registerSqlFactory(Trigger.class, SqlType.CREATE, SapHanaCreateTriggerFactory.class);
		registerSqlFactory(Synonym.class, SqlType.CREATE, SapHanaCreateSynonymFactory.class);
		registerSqlFactory(PublicSynonym.class, SqlType.CREATE, SapHanaCreatePublicSynonymFactory.class);
		registerSqlFactory(PublicSynonym.class, SqlType.DROP, SapHanaDropPublicSynonymFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.View.class, SqlType.CREATE, SapHanaCreateViewFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Event.class, SqlType.CREATE, SapHanaCreateEventFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Event.class, SqlType.DROP, SapHanaDropEventFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.PublicDbLink.class, SqlType.CREATE,
				SapHanaCreatePublicDbLinkFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.PublicDbLink.class, SqlType.DROP,
				SapHanaDropPublicDbLinkFactory.class);
		for (final Class<?> type : java.util.List.<Class<?>>of(dev.sqlapp.data.schemas.Event.class,
				dev.sqlapp.data.schemas.PublicDbLink.class)) {
			registerSqlFactory(type, dev.sqlapp.data.schemas.State.Added, SqlType.CREATE);
			registerSqlFactory(type, dev.sqlapp.data.schemas.State.Deleted, SqlType.DROP);
		}
		registerSqlFactory(Table.class, SqlType.CREATE, SapHanaCreateTableFactory.class);
		registerSqlFactory(Table.class, SqlType.ALTER, SapHanaAlterTableFactory.class);
		registerSqlFactory(Table.class, SqlType.DROP, SapHanaDropTableFactory.class);
		registerSqlFactory(Table.class, SqlType.CREATE_TEMPORARY, SapHahaCreateTemporaryTableFactory.class);
		registerSqlFactory(Table.class, SqlType.TRUNCATE_TEMPORARY, SapHanaTruncateTemporaryTableFactory.class);
		registerSqlFactory(Table.class, SqlType.LOCK, SapHanaLockTableFactory.class);
		registerSqlFactory(Table.class, SqlType.ANALYZE, SapHanaAnalyzeTableFactory.class);
		registerSqlFactory(Table.class, SqlType.OPTIMIZE, SapHanaOptimizeTableFactory.class);
		registerSqlFactory(Table.class, SqlType.CREATE_STATISTICS, SapHanaCreateStatisticsFactory.class);
		registerSqlFactory(Table.class, SqlType.SELECT_FOR_APP, SapHanaSelectForAppFactory.class);
		registerSqlFactory(Table.class, SqlType.MERGE, SapHanaMergeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.UniqueConstraint.class, SqlType.CREATE,
				SapHanaCreateUniqueConstraintFactory.class);
		registerSqlFactory(Index.class, SqlType.CREATE, SapHanaCreateIndexFactory.class);
		registerSqlFactory(Index.class, SqlType.DROP, SapHanaDropIndexFactory.class);
		registerSqlFactory(SqlType.DDL_AUTOCOMMIT_OFF, SapHanaDdlAutoCommitOffFactory.class);
		registerSqlFactory(SqlType.DDL_AUTOCOMMIT_ON, SapHanaDdlAutoCommitOnFactory.class);
		//
		registerSqlFactory(Partition.class, SqlType.TRUNCATE, SapHanaTruncatePartitionFactory.class);
		//
		registerSqlFactory(Sequence.class, SqlType.CREATE, SapHanaCreateSequenceFactory.class);
		registerSqlFactory(Sequence.class, SqlType.ALTER, SapHanaAlterSequenceFactory.class);
		registerSqlFactory(Sequence.class, SqlType.SEQUENCE_NEXT_VALUES, SapHanaSequenceNextValuesFactory.class);
	}

	/** A changed scheduler job or remote source is dropped and created again. */
	@Override
	protected boolean replacedOnChange(final Object dbObject) {
		return dbObject instanceof dev.sqlapp.data.schemas.Event
				|| dbObject instanceof dev.sqlapp.data.schemas.PublicDbLink || super.replacedOnChange(dbObject);
	}
}
