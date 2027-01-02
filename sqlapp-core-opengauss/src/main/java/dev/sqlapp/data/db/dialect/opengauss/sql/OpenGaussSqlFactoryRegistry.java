/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres92SqlFactoryRegistry;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres93AlterMaterializedViewFactory;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres93DropMaterializedViewFactory;
import dev.sqlapp.data.db.dialect.postgres.sql.Postgres93RefreshMaterializedViewFactory;
import dev.sqlapp.data.db.sql.DropNamedObjectFactory;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.MaterializedView;
import dev.sqlapp.data.schemas.Package;
import dev.sqlapp.data.schemas.PackageBody;
import dev.sqlapp.data.schemas.State;
import dev.sqlapp.data.schemas.Synonym;
import dev.sqlapp.data.schemas.Table;

/**
 * openGauss SQL factories: the PostgreSQL 9.2 factories with openGauss tables,
 * the materialized views that openGauss provides, synonyms and packages.
 */
public class OpenGaussSqlFactoryRegistry extends Postgres92SqlFactoryRegistry {
	public OpenGaussSqlFactoryRegistry(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(Table.class, SqlType.CREATE, OpenGaussCreateTableFactory.class);
		registerSqlFactory(Table.class, SqlType.ALTER, OpenGaussAlterTableFactory.class);
		registerSqlFactory(Table.class, SqlType.MERGE, OpenGaussMergeFactory.class);
		registerSqlFactory(MaterializedView.class, SqlType.CREATE, OpenGaussCreateMaterializedViewFactory.class);
		registerSqlFactory(MaterializedView.class, SqlType.ALTER, Postgres93AlterMaterializedViewFactory.class);
		registerSqlFactory(MaterializedView.class, SqlType.DROP, Postgres93DropMaterializedViewFactory.class);
		registerSqlFactory(MaterializedView.class, SqlType.REFRESH, Postgres93RefreshMaterializedViewFactory.class);
		registerSqlFactory(Index.class, SqlType.CREATE, OpenGaussCreateIndexFactory.class);
		registerSqlFactory(Index.class, SqlType.DROP, DropNamedObjectFactory.class);
		registerSqlFactory(Synonym.class, SqlType.CREATE, OpenGaussCreateSynonymFactory.class);
		registerSqlFactory(Synonym.class, SqlType.ALTER, OpenGaussCreateSynonymFactory.class);
		registerSqlFactory(Synonym.class, SqlType.DROP, DropNamedObjectFactory.class);
		registerSqlFactory(Package.class, SqlType.CREATE, OpenGaussCreatePackageFactory.class);
		registerSqlFactory(Package.class, SqlType.ALTER, OpenGaussCreatePackageFactory.class);
		registerSqlFactory(Package.class, SqlType.DROP, OpenGaussDropPackageFactory.class);
		registerSqlFactory(PackageBody.class, SqlType.CREATE, OpenGaussCreatePackageBodyFactory.class);
		registerSqlFactory(PackageBody.class, SqlType.ALTER, OpenGaussCreatePackageBodyFactory.class);
		registerSqlFactory(PackageBody.class, SqlType.DROP, OpenGaussDropPackageBodyFactory.class);
	}

	@Override
	protected void initializeAllStateSqls() {
		super.initializeAllStateSqls();
		registerSqlFactory(Package.class, State.Modified, SqlType.ALTER);
		registerSqlFactory(PackageBody.class, State.Modified, SqlType.ALTER);
	}
}
