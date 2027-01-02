/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-virtica.
 *
 * sqlapp-core-virtica is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-virtica is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-virtica.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.vertica.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SimpleSqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Sequence;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.View;

public class VerticaSqlFactoryRegistry extends SimpleSqlFactoryRegistry {

	public VerticaSqlFactoryRegistry(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(Table.class, SqlType.MERGE, VerticaMergeFactory.class);
		registerSqlFactory(Table.class, SqlType.ANALYZE, VerticaAnalyzeTableFactory.class);
		registerSqlFactory(Table.class, SqlType.LOCK, VerticaLockTableFactory.class);
		registerSqlFactory(Table.class, SqlType.OPTIMIZE, VerticaOptimizeTableFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.GRANT,
				VerticaPrivilegeFactories.GrantObject.class);
		registerSqlFactory(dev.sqlapp.data.schemas.ObjectPrivilege.class, SqlType.REVOKE,
				VerticaPrivilegeFactories.RevokeObject.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoutinePrivilege.class, SqlType.GRANT,
				VerticaPrivilegeFactories.GrantRoutine.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoutinePrivilege.class, SqlType.REVOKE,
				VerticaPrivilegeFactories.RevokeRoutine.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Schema.class, SqlType.CREATE, VerticaCreateSchemaFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Projection.class, SqlType.DROP, VerticaDropProjectionFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Projection.class, SqlType.ALTER,
				VerticaAlterProjectionFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.UniqueConstraint.class, SqlType.CREATE,
				VerticaCreateUniqueConstraintFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.CheckConstraint.class, SqlType.CREATE,
				VerticaCreateCheckConstraintFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Index.class, SqlType.CREATE, VerticaCreateIndexFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Index.class, SqlType.DROP, VerticaDropIndexFactory.class);
		registerSqlFactory(Table.class, SqlType.INSERT, VerticaInsertFactory.class);
		registerSqlFactory(Table.class, SqlType.CREATE, VerticaCreateTableFactory.class);
		registerSqlFactory(Table.class, SqlType.DROP, VerticaDropTableFactory.class);
		registerSqlFactory(Table.class, SqlType.CREATE_TEMPORARY, VerticaCreateTemporaryTableFactory.class);
		registerSqlFactory(Table.class, SqlType.TRUNCATE_TEMPORARY, VerticaTruncateTemporaryTableFactory.class);
		registerSqlFactory(Sequence.class, SqlType.CREATE, VerticaCreateSequenceFactory.class);
		registerSqlFactory(Sequence.class, SqlType.ALTER, VerticaAlterSequenceFactory.class);
		registerSqlFactory(Sequence.class, SqlType.DROP, VerticaDropSequenceFactory.class);
		registerSqlFactory(Sequence.class, SqlType.SEQUENCE_NEXT_VALUES, VerticaSequenceNextValuesFactory.class);
		registerSqlFactory(View.class, SqlType.CREATE, VerticaCreateViewFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Function.class, SqlType.CREATE, VerticaCreateFunctionFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Function.class, SqlType.DROP, VerticaDropFunctionFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Procedure.class, SqlType.CREATE,
				VerticaCreateProcedureFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Procedure.class, SqlType.DROP, VerticaDropProcedureFactory.class);
		registerSqlFactory(View.class, SqlType.DROP, VerticaDropViewFactory.class);
	}

}
