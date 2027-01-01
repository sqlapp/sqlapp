/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sqlserver.
 *
 * sqlapp-core-sqlserver is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-sqlserver is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-sqlserver.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.sqlserver.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Assembly;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.PartitionFunction;
import dev.sqlapp.data.schemas.PartitionScheme;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.Procedure;
import dev.sqlapp.data.schemas.State;
import dev.sqlapp.data.schemas.Synonym;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Trigger;
import dev.sqlapp.data.schemas.View;

public class SqlServer2005SqlFactoryRegistry extends SqlServerSqlFactoryRegistry {

	public SqlServer2005SqlFactoryRegistry(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void setDialect(dev.sqlapp.data.db.sql.SqlFactory<?> factory, Object source) {
		super.setDialect(factory, source);
		// A hand-authored Schema has the generic default dialect. Keep the explicitly
		// selected SQL Server registry.
		Object sourceDialect = source == null ? null : dev.sqlapp.util.SimpleBeanUtils.getValue(source, "dialect");
		if (factory != null && !(sourceDialect instanceof dev.sqlapp.data.db.dialect.sqlserver.SqlServer2000))
			factory.setDialect(getDialect());
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(dev.sqlapp.data.schemas.PublicDbLink.class, SqlType.DROP, SqlServer2005DropPublicDbLinkFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.TableSpace.class, SqlType.CREATE, SqlServer2005CreateTableSpaceFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.TableSpace.class, SqlType.DROP, SqlServer2005DropTableSpaceFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.User.class, SqlType.CREATE, SqlServer2005CreateUserFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.User.class, SqlType.DROP, SqlServer2005DropUserFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Rule.class, SqlType.CREATE, SqlServer2005CreateRuleFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Rule.class, SqlType.DROP, SqlServer2005DropRuleFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Domain.class, SqlType.CREATE, SqlServer2005CreateDomainFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Domain.class, SqlType.DROP, SqlServer2005DropDomainFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoutinePrivilege.class, SqlType.GRANT, SqlServer2005GrantRoutinePrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoutinePrivilege.class, SqlType.REVOKE, SqlServer2005RevokeRoutinePrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.GRANT, SqlServer2005GrantObjectPrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.REVOKE, SqlServer2005RevokeObjectPrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ColumnPrivilege.class, SqlType.GRANT, SqlServer2005GrantColumnPrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ColumnPrivilege.class, SqlType.REVOKE, SqlServer2005RevokeColumnPrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Role.class, SqlType.CREATE, SqlServer2005CreateRoleFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Role.class, SqlType.DROP, SqlServer2005DropRoleFactory.class);
		registerSqlFactory(Synonym.class, SqlType.CREATE, SqlServer2005CreateSynonymFactory.class);
		registerSqlFactory(Synonym.class, SqlType.ALTER, SqlServer2005AlterSynonymFactory.class);
		registerSqlFactory(Synonym.class, SqlType.DROP, SqlServer2005DropSynonymFactory.class);
		registerSqlFactory(CheckConstraint.class, SqlType.CREATE, SqlServer2005CreateCheckConstraintFactory.class);
		registerSqlFactory(ForeignKeyConstraint.class, SqlType.CREATE,
				SqlServer2005CreateForeignKeyConstraintFactory.class);
		registerSqlFactory(Table.class, SqlType.CREATE, SqlServer2005CreateTableFactory.class);
		registerSqlFactory(Table.class, SqlType.ALTER, SqlServer2005AlterTableFactory.class);
		registerSqlFactory(Table.class, SqlType.ANALYZE, SqlServerAnalyzeTableFactory.class);
		registerSqlFactory(Table.class, SqlType.OPTIMIZE, SqlServerOptimizeTableFactory.class);
		registerSqlFactory(Table.class, SqlType.DROP, SqlServer2005DropTableFactory.class);
		// Index
		registerSqlFactory(Index.class, SqlType.CREATE, SqlServer2005CreateIndexFactory.class);
		//
		registerSqlFactory(Partitioning.class, SqlType.CREATE, SqlServer2005CreatePartitioningFactory.class);
		//
		registerSqlFactory(Assembly.class, SqlType.CREATE, SqlServer2005CreateAssemblyFactory.class);
		//
		registerSqlFactory(Function.class, SqlType.CREATE, SqlServer2005CreateFunctionFactory.class);
		registerSqlFactory(Function.class, SqlType.DROP, SqlServer2005DropFunctionFactory.class);
		//
		registerSqlFactory(Procedure.class, SqlType.CREATE, SqlServer2005CreateProcedureFactory.class);
		// View
		registerSqlFactory(View.class, SqlType.CREATE, SqlServer2005CreateViewFactory.class);
		// Trigger
		registerSqlFactory(Trigger.class, SqlType.CREATE, SqlServer2005CreateTriggerFactory.class);
		//
		registerSqlFactory(PartitionScheme.class, SqlType.CREATE, SqlServer2005CreatePartitionSchemeFactory.class);
		registerSqlFactory(PartitionScheme.class, SqlType.ALTER, SqlServer2005AlterPartitionSchemeFactory.class);
		registerSqlFactory(PartitionScheme.class, SqlType.DROP, SqlServer2005DropPartitionSchemeFactory.class);
		//
		registerSqlFactory(PartitionFunction.class, SqlType.CREATE, SqlServer2005CreatePartitionFunctionFactory.class);
		registerSqlFactory(PartitionFunction.class, SqlType.DROP, SqlServer2005DropPartitionFunctionFactory.class);
		registerSqlFactory(PartitionFunction.class, SqlType.ALTER, SqlServer2005AlterPartitionFunctionFactory.class);
	}

	@Override
	protected void initializeAllStateSqls() {
		super.initializeAllStateSqls();
		registerSqlFactory(Synonym.class, State.Added, SqlType.CREATE);
		registerSqlFactory(Synonym.class, State.Deleted, SqlType.DROP);
		registerSqlFactory(Synonym.class, State.Modified, SqlType.ALTER);
	}
}
