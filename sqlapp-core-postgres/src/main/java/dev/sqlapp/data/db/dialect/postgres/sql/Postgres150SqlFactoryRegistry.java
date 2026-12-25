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
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.Index;

public class Postgres150SqlFactoryRegistry extends Postgres140SqlFactoryRegistry {

	public Postgres150SqlFactoryRegistry(Dialect dialect) {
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
		registerSqlFactory(dev.sqlapp.data.schemas.UniqueConstraint.class, SqlType.CREATE,
				Postgres150CreateUniqueConstraintFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.View.class, dev.sqlapp.data.db.sql.SqlType.CREATE,
				Postgres150CreateViewFactory.class);
		// Table
		registerSqlFactory(Table.class, SqlType.MERGE, Postgres150MergeFactory.class);
		registerSqlFactory(Index.class, SqlType.CREATE, Postgres150CreateIndexFactory.class);
	}
}
