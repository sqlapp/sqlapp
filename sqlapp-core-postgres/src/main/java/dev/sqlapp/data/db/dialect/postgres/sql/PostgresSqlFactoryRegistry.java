/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-postgres.
 *
 * sqlapp-core-postgres is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-postgres is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-postgres.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.postgres.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SimpleSqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.ColumnPrivilege;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.RoutinePrivilege;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.ObjectPrivilege;
import dev.sqlapp.data.schemas.Operator;
import dev.sqlapp.data.schemas.OperatorClass;
import dev.sqlapp.data.schemas.Role;
import dev.sqlapp.data.schemas.RoleMember;
import dev.sqlapp.data.schemas.Rule;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.TableSpace;
import dev.sqlapp.data.schemas.Trigger;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.data.schemas.UniqueConstraint;
import dev.sqlapp.data.schemas.User;
import dev.sqlapp.data.schemas.View;

public class PostgresSqlFactoryRegistry extends SimpleSqlFactoryRegistry {

	public PostgresSqlFactoryRegistry(Dialect dialect) {
		super(dialect);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.dialect.operation.SimpleDbOperationRegistry#
	 * initializeAllStateOperation()
	 */
	@Override
	protected void initializeAllStateSqls() {
		super.initializeAllStateSqls();
		registerSqlFactory(Sequence.class, dev.sqlapp.data.schemas.State.Modified, SqlType.ALTER);
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.dialect.operation.SimpleDbOperationRegistry#
	 * initializeAllSqlOperation()
	 */
	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(SqlType.CHECKPOINT, PostgresCheckpointFactory.class);
		registerSqlFactory(Table.class, SqlType.COPY_FROM, PostgresCopyFromFactory.class);
		registerSqlFactory(Table.class, SqlType.COPY_TO, PostgresCopyToFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Catalog.class, SqlType.CREATE, PostgresCreateCatalogFactory.class);
		registerSqlFactory(Schema.class, SqlType.CREATE, PostgresCreateSchemaFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Catalog.class, SqlType.ALTER, PostgresAlterCatalogFactory.class);
		registerSqlFactory(Schema.class, SqlType.ALTER, PostgresAlterSchemaFactory.class);
		// Table
		registerSqlFactory(Table.class, SqlType.CREATE, PostgresCreateTableFactory.class);
		registerSqlFactory(Table.class, SqlType.DROP, PostgresDropTableFactory.class);
		registerSqlFactory(Table.class, SqlType.CREATE_TEMPORARY, PostgresCreateTemporaryTableFactory.class);
		registerSqlFactory(Table.class, SqlType.TRUNCATE_TEMPORARY, PostgresTruncateTemporaryTableFactory.class);
		registerSqlFactory(Table.class, SqlType.ALTER, PostgresAlterTableFactory.class);
		registerSqlFactory(Table.class, SqlType.LOCK, PostgresLockTableFactory.class);
		// Composite type
		registerSqlFactory(Type.class, SqlType.CREATE, PostgresCreateTypeFactory.class);
		// View
		registerSqlFactory(View.class, SqlType.CREATE, PostgresCreateViewFactory.class);
		// Index
		registerSqlFactory(Index.class, SqlType.CREATE, PostgresCreateIndexFactory.class);
		// CheckConstraint
		registerSqlFactory(CheckConstraint.class, SqlType.CREATE, PostgresCreateCheckConstraintFactory.class);
		// UniqueConstraint
		registerSqlFactory(UniqueConstraint.class, SqlType.CREATE, PostgresCreateUniqueConstraintFactory.class);
		// ForeignKeyConstraint
		registerSqlFactory(ForeignKeyConstraint.class, SqlType.CREATE, PostgresCreateForeignKeyConstraintFactory.class);
		// Trigger
		registerSqlFactory(Trigger.class, SqlType.CREATE, PostgresCreateTriggerFactory.class);
		registerSqlFactory(Trigger.class, SqlType.DROP, PostgresDropTriggerFactory.class);
		// Operator
		registerSqlFactory(Operator.class, SqlType.CREATE, PostgresCreateOperatorFactory.class);
		registerSqlFactory(Operator.class, SqlType.DROP, PostgresDropOperatorFactory.class);
		registerSqlFactory(Operator.class, SqlType.ALTER, PostgresAlterOperatorFactory.class);
		// OperatorClass
		registerSqlFactory(OperatorClass.class, SqlType.CREATE, PostgresCreateOperatorClassFactory.class);
		registerSqlFactory(OperatorClass.class, SqlType.DROP, PostgresDropOperatorClassFactory.class);
		registerSqlFactory(OperatorClass.class, SqlType.ALTER, PostgresAlterOperatorClassFactory.class);
		//
		registerSqlFactory(Schema.class, SqlType.SET_SEARCH_PATH_TO_SCHEMA, PostgresSetSearchPathToSchemaFactory.class);
		//
		registerSqlFactory(Sequence.class, SqlType.CREATE, PostgresCreateSequenceFactory.class);
		registerSqlFactory(Sequence.class, SqlType.ALTER, PostgresAlterSequenceFactory.class);
		//
		registerSqlFactory(Function.class, SqlType.CREATE, PostgresCreateFunctionFactory.class);
		registerSqlFactory(Function.class, SqlType.DROP, PostgresDropFunctionFactory.class);
		registerSqlFactory(Function.class, SqlType.ALTER, PostgresAlterFunctionFactory.class);
		registerSqlFactory(RoutinePrivilege.class, SqlType.GRANT, PostgresGrantRoutinePrivilegeFactory.class);
		registerSqlFactory(RoutinePrivilege.class, SqlType.REVOKE, PostgresRevokeRoutinePrivilegeFactory.class);
		registerSqlFactory(ObjectPrivilege.class, SqlType.GRANT, PostgresGrantObjectPrivilegeFactory.class);
		registerSqlFactory(ObjectPrivilege.class, SqlType.REVOKE, PostgresRevokeObjectPrivilegeFactory.class);
		registerSqlFactory(ColumnPrivilege.class, SqlType.GRANT, PostgresGrantColumnPrivilegeFactory.class);
		registerSqlFactory(ColumnPrivilege.class, SqlType.REVOKE, PostgresRevokeColumnPrivilegeFactory.class);
		registerSqlFactory(RoleMember.class, SqlType.GRANT, PostgresGrantRoleMemberFactory.class);
		registerSqlFactory(RoleMember.class, SqlType.REVOKE, PostgresRevokeRoleMemberFactory.class);
		// Cluster-wide objects
		registerSqlFactory(Role.class, SqlType.CREATE, PostgresCreateRoleFactory.class);
		registerSqlFactory(Role.class, SqlType.ALTER, PostgresAlterRoleFactory.class);
		registerSqlFactory(User.class, SqlType.CREATE, PostgresCreateUserFactory.class);
		registerSqlFactory(User.class, SqlType.ALTER, PostgresAlterUserFactory.class);
		registerSqlFactory(TableSpace.class, SqlType.CREATE, PostgresCreateTableSpaceFactory.class);
		registerSqlFactory(TableSpace.class, SqlType.ALTER, PostgresAlterTableSpaceFactory.class);
		// Rule
		registerSqlFactory(Rule.class, SqlType.CREATE, PostgresCreateRuleFactory.class);
		registerSqlFactory(Rule.class, SqlType.DROP, PostgresDropRuleFactory.class);
		//
		registerSqlFactory(Table.class, SqlType.DEFRAG, PostgresDefragTableFactory.class);
		//
		registerSqlFactory(Table.class, SqlType.DEFRAG_FULL, PostgresDefragFullTableFactory.class);
		// Sequence
		registerSqlFactory(Sequence.class, SqlType.SEQUENCE_NEXT_VALUES, PostgresSequenceNextValuesFactory.class);
	}

	/** A changed rule is dropped and created again. */
	@Override
	protected boolean replacedOnChange(final Object dbObject) {
		return dbObject instanceof Rule || super.replacedOnChange(dbObject);
	}
}
