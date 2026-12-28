/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-oracle.
 *
 * sqlapp-core-oracle is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-oracle is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-oracle.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.oracle.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SimpleSqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.CheckConstraint;
import dev.sqlapp.data.schemas.Dimension;
import dev.sqlapp.data.schemas.Directory;
import dev.sqlapp.data.schemas.Domain;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.MaterializedView;
import dev.sqlapp.data.schemas.MaterializedViewLog;
import dev.sqlapp.data.schemas.Package;
import dev.sqlapp.data.schemas.PackageBody;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.Procedure;
import dev.sqlapp.data.schemas.PublicSynonym;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.Synonym;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Trigger;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.data.schemas.TypeBody;
import dev.sqlapp.data.schemas.UniqueConstraint;

public class OracleSqlFactoryRegistry extends SimpleSqlFactoryRegistry {

	public OracleSqlFactoryRegistry(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllStateSqls() {
		super.initializeAllStateSqls();
		registerSqlFactory(Sequence.class, dev.sqlapp.data.schemas.State.Modified, SqlType.ALTER);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(dev.sqlapp.data.schemas.CheckConstraint.class, SqlType.VALIDATE_CONSTRAINT,
				OracleValidateConstraintFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ForeignKeyConstraint.class, SqlType.VALIDATE_CONSTRAINT,
				OracleValidateConstraintFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.UniqueConstraint.class, SqlType.VALIDATE_CONSTRAINT,
				OracleValidateConstraintFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.NotNullConstraint.class, SqlType.VALIDATE_CONSTRAINT,
				OracleValidateConstraintFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.View.class, SqlType.CREATE, OracleCreateViewFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.View.class, SqlType.ALTER, OracleCreateViewFactory.class);
		// Catalog
		registerSqlFactory(dev.sqlapp.data.schemas.Catalog.class, SqlType.ALTER, OracleAlterCatalogFactory.class);
		// Schema
		registerSqlFactory(Schema.class, SqlType.CREATE, OracleCreateSchemaFactory.class);
		registerSqlFactory(Schema.class, SqlType.ALTER, OracleAlterSchemaFactory.class);
		// Table
		registerSqlFactory(Table.class, SqlType.CREATE, OracleCreateTableFactory.class);
		registerSqlFactory(Table.class, SqlType.CREATE_TEMPORARY, OracleCreateTemporaryTableFactory.class);
		registerSqlFactory(Table.class, SqlType.ALTER, OracleAlterTableFactory.class);
		registerSqlFactory(Table.class, SqlType.MERGE, OracleMergeFactory.class);
		registerSqlFactory(Table.class, SqlType.LOCK, OracleLockTableFactory.class);
		registerSqlFactory(Table.class, SqlType.TRUNCATE_TEMPORARY, OracleTruncateTemporaryTableFactory.class);
		// Index
		registerSqlFactory(Index.class, SqlType.CREATE, OracleCreateIndexFactory.class);
		registerSqlFactory(Index.class, SqlType.ALTER, OracleAlterIndexFactory.class);
		registerSqlFactory(Index.class, SqlType.REBUILD, OracleRebuildIndexFactory.class);
		// ForeignKeyConstraint
		registerSqlFactory(ForeignKeyConstraint.class, SqlType.CREATE, OracleCreateForeignKeyConstraintFactory.class);
		// UniqueConstraint
		registerSqlFactory(UniqueConstraint.class, SqlType.CREATE, OracleCreateUniqueConstraintFactory.class);
		// CheckConstraint
		registerSqlFactory(CheckConstraint.class, SqlType.CREATE, OracleCreateCheckConstraintFactory.class);
		// Partitioning
		registerSqlFactory(Partitioning.class, SqlType.CREATE, OracleCreatePartitioningFactory.class);
		// Sequence
		registerSqlFactory(Sequence.class, SqlType.CREATE, OracleCreateSequenceFactory.class);
		registerSqlFactory(Sequence.class, SqlType.ALTER, OracleAlterSequenceFactory.class);
		registerSqlFactory(Sequence.class, SqlType.SEQUENCE_NEXT_VALUES, OracleSequenceNextValuesFactory.class);
		// Synonym
		registerSqlFactory(Synonym.class, SqlType.CREATE, OracleCreateSynonymFactory.class);
		registerSqlFactory(Synonym.class, SqlType.ALTER, OracleCreateSynonymFactory.class);
		// Public Synonym
		registerSqlFactory(PublicSynonym.class, SqlType.CREATE, OracleCreatePublicSynonymFactory.class);
		registerSqlFactory(PublicSynonym.class, SqlType.ALTER, OracleCreatePublicSynonymFactory.class);
		registerSqlFactory(PublicSynonym.class, SqlType.DROP, OracleDropPublicSynonymFactory.class);
		// Dimension
		registerSqlFactory(Dimension.class, SqlType.CREATE, OracleCreateDimensionFactory.class);
		// Function
		registerSqlFactory(Function.class, SqlType.CREATE, OracleCreateFunctionFactory.class);
		registerSqlFactory(Function.class, SqlType.ALTER, OracleAlterRoutineFactory.class);
		// Procedure
		registerSqlFactory(Procedure.class, SqlType.CREATE, OracleCreateProcedureFactory.class);
		registerSqlFactory(Procedure.class, SqlType.ALTER, OracleAlterRoutineFactory.class);
		// Trigger
		registerSqlFactory(Trigger.class, SqlType.CREATE, OracleCreateTriggerFactory.class);
		// Trigger
		registerSqlFactory(Trigger.class, SqlType.ALTER, OracleAlterTriggerFactory.class);
		// Package
		registerSqlFactory(Package.class, SqlType.CREATE, OracleCreatePackageFactory.class);
		registerSqlFactory(Package.class, SqlType.DROP, OracleDropPackageFactory.class);
		// Package Body
		registerSqlFactory(PackageBody.class, SqlType.CREATE, OracleCreatePackageBodyFactory.class);
		registerSqlFactory(PackageBody.class, SqlType.DROP, OracleDropPackageBodyFactory.class);
		//
		// Domain
		registerSqlFactory(Domain.class, SqlType.CREATE, OracleCreateDomainFactory.class);
		registerSqlFactory(Domain.class, SqlType.DROP, OracleDropDomainFactory.class);
		// TYPE
		registerSqlFactory(Type.class, SqlType.CREATE, OracleCreateTypeFactory.class);
		registerSqlFactory(Type.class, SqlType.DROP, OracleDropTypeFactory.class);
		// TYPE BODY
		registerSqlFactory(TypeBody.class, SqlType.CREATE, OracleCreateTypeBodyFactory.class);
		registerSqlFactory(TypeBody.class, SqlType.DROP, OracleDropTypeBodyFactory.class);
		// MaterializedView
		registerSqlFactory(MaterializedView.class, SqlType.CREATE, OracleCreateMaterializedViewFactory.class);
		registerSqlFactory(MaterializedView.class, SqlType.REFRESH, OracleRefreshMaterializedViewFactory.class);
		registerSqlFactory(MaterializedView.class, SqlType.DROP, OracleDropMaterializedViewFactory.class);
		// MaterializedView Log
		registerSqlFactory(MaterializedViewLog.class, SqlType.CREATE, OracleCreateMaterializedViewLogFactory.class);
		registerSqlFactory(MaterializedViewLog.class, SqlType.DROP, OracleDropMaterializedViewLogFactory.class);
		// Directory
		registerSqlFactory(Directory.class, SqlType.CREATE, OracleCreateDirectoryFactory.class);
	}
}
