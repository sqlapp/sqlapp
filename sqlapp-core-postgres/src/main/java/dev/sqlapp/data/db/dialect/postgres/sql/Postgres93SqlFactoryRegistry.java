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
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.db.sql.DropNamedObjectFactory;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.MaterializedView;
import dev.sqlapp.data.schemas.State;

public class Postgres93SqlFactoryRegistry extends Postgres92SqlFactoryRegistry {

	public Postgres93SqlFactoryRegistry(Dialect dialect) {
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
		registerSqlFactory(MaterializedView.class, State.Modified, SqlType.ALTER);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(MaterializedView.class, SqlType.CREATE, Postgres93CreateMaterializedViewFactory.class);
		registerSqlFactory(MaterializedView.class, SqlType.ALTER, Postgres93AlterMaterializedViewFactory.class);
		registerSqlFactory(MaterializedView.class, SqlType.DROP, Postgres93DropMaterializedViewFactory.class);
		registerSqlFactory(MaterializedView.class, SqlType.REFRESH, Postgres93RefreshMaterializedViewFactory.class);
		registerSqlFactory(Index.class, SqlType.DROP, DropNamedObjectFactory.class);
	}

}
