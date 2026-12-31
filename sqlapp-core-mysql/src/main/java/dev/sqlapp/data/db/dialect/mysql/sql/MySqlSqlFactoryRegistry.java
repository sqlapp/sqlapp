/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-mysql.
 *
 * sqlapp-core-mysql is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-mysql is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-mysql.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.mysql.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.MySql800;
import dev.sqlapp.data.db.dialect.mysql.MySql564;
import dev.sqlapp.data.db.sql.SimpleSqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Event;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.Procedure;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Trigger;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.data.schemas.View;
import dev.sqlapp.data.schemas.RoutinePrivilege;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoleMember;

public class MySqlSqlFactoryRegistry extends SimpleSqlFactoryRegistry {

	public MySqlSqlFactoryRegistry(Dialect dialect) {
		super(dialect);
	}

	/**
	 * Table,View,MaterializedView以外のSQLコマンドを登録します
	 */
	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		if ("MySQL".equalsIgnoreCase(getDialect().getProductName())) {
			if (getDialect() instanceof dev.sqlapp.data.db.dialect.mysql.MySql576) {
				registerSqlFactory(dev.sqlapp.data.schemas.TableSpace.class, SqlType.CREATE, MySqlCreateTableSpaceFactory.class);
				registerSqlFactory(dev.sqlapp.data.schemas.TableSpace.class, SqlType.DROP, MySqlDropTableSpaceFactory.class);
			}
			if (getDialect() instanceof MySql564) {
				registerSqlFactory(dev.sqlapp.data.schemas.User.class, SqlType.CREATE, MySqlCreateUserFactory.class);
				registerSqlFactory(dev.sqlapp.data.schemas.User.class, SqlType.DROP, MySqlDropUserFactory.class);
			}
			registerSqlFactory(dev.sqlapp.data.schemas.SchemaPrivilege.class, SqlType.GRANT,
					MySqlGrantSchemaPrivilegeFactory.class);
			registerSqlFactory(dev.sqlapp.data.schemas.SchemaPrivilege.class, SqlType.REVOKE,
					MySqlRevokeSchemaPrivilegeFactory.class);
			registerSqlFactory(dev.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.GRANT,
					MySqlGrantObjectPrivilegeFactory.class);
			registerSqlFactory(dev.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.REVOKE,
					MySqlRevokeObjectPrivilegeFactory.class);
			registerSqlFactory(dev.sqlapp.data.schemas.ColumnPrivilege.class, SqlType.GRANT,
					MySqlGrantColumnPrivilegeFactory.class);
			registerSqlFactory(dev.sqlapp.data.schemas.ColumnPrivilege.class, SqlType.REVOKE,
					MySqlRevokeColumnPrivilegeFactory.class);
			registerSqlFactory(dev.sqlapp.data.schemas.UserPrivilege.class, SqlType.GRANT,
					MySqlGrantUserPrivilegeFactory.class);
			registerSqlFactory(dev.sqlapp.data.schemas.UserPrivilege.class, SqlType.REVOKE,
					MySqlRevokeUserPrivilegeFactory.class);
		}
		if (getDialect() instanceof MySql800 && "MySQL".equalsIgnoreCase(getDialect().getProductName())) {
			registerSqlFactory(Role.class, SqlType.CREATE, MySqlCreateRoleFactory.class);
			registerSqlFactory(Role.class, SqlType.DROP, MySqlDropRoleFactory.class);
			registerSqlFactory(RoleMember.class, SqlType.GRANT, MySqlGrantRoleMemberFactory.class);
			registerSqlFactory(RoleMember.class, SqlType.REVOKE, MySqlRevokeRoleMemberFactory.class);
		}
		registerSqlFactory(RoutinePrivilege.class, SqlType.GRANT, MySqlGrantRoutinePrivilegeFactory.class);
		registerSqlFactory(RoutinePrivilege.class, SqlType.REVOKE, MySqlRevokeRoutinePrivilegeFactory.class);
		// Catalog
		registerSqlFactory(dev.sqlapp.data.schemas.Catalog.class, SqlType.ALTER, MySqlAlterCatalogFactory.class);
		// Schema
		registerSqlFactory(Schema.class, SqlType.CREATE, MySqlCreateSchemaFactory.class);
		registerSqlFactory(Schema.class, SqlType.ALTER, MySqlAlterSchemaFactory.class);
		registerSqlFactory(Schema.class, SqlType.SET_SEARCH_PATH_TO_SCHEMA, MySqlSetSearchPathToSchemaFactory.class);
		// Function
		registerSqlFactory(Function.class, SqlType.CREATE, MySqlCreateFunctionFactory.class);
		// Procedure
		registerSqlFactory(Procedure.class, SqlType.CREATE, MySqlCreateProcedureFactory.class);
		// Table
		registerSqlFactory(Table.class, SqlType.CREATE, MySqlCreateTableFactory.class);
		registerSqlFactory(View.class, SqlType.CREATE, MySqlCreateViewFactory.class);
		registerSqlFactory(Table.class, SqlType.CREATE_TEMPORARY, MySqlCreateTemporaryTableFactory.class);
		registerSqlFactory(Table.class, SqlType.TRUNCATE_TEMPORARY, MySqlTruncateTemporaryTableFactory.class);
		registerSqlFactory(Table.class, SqlType.ALTER, MySqlAlterTableFactory.class);
		registerSqlFactory(Table.class, SqlType.DROP, MySqlDropTableFactory.class);
		registerSqlFactory(Table.class, SqlType.ANALYZE, MySqlAnalyzeTableFactory.class);
		registerSqlFactory(Table.class, SqlType.OPTIMIZE, MySqlOptimizeTableFactory.class);
		registerSqlFactory(Table.class, SqlType.MERGE, MySqlMergeFactory.class);
		registerSqlFactory(Table.class, SqlType.LOCK, MySqlLockTableFactory.class);
		// UniqueConstraint
		registerSqlFactory(UniqueConstraint.class, SqlType.CREATE, MySqlCreateUniqueConstraintFactory.class);
		// CheckConstraint
		registerSqlFactory(CheckConstraint.class, SqlType.CREATE, MySqlCreateCheckConstraintFactory.class);
		// ForeignKeyConstraint
		registerSqlFactory(ForeignKeyConstraint.class, SqlType.CREATE, MySqlForeignKeyConstraintFactory.class);
		// Trigger
		registerSqlFactory(Trigger.class, SqlType.CREATE, MySqlCreateTriggerFactory.class);
		registerSqlFactory(Trigger.class, SqlType.DROP, MySqlDropTriggerFactory.class);
		// Index
		registerSqlFactory(Index.class, SqlType.CREATE, MySqlCreateIndexFactory.class);
		registerSqlFactory(Index.class, SqlType.DROP, MySqlDropIndexFactory.class);
		// Partitioning
		registerSqlFactory(Partitioning.class, SqlType.CREATE, MySqlCreatePartitioningFactory.class);
		//
		registerSqlFactory(Event.class, SqlType.CREATE, MySqlCreateEventFactory.class);
	}
}
