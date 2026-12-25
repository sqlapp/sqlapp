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
import dev.sqlapp.data.schemas.ExcludeConstraint;
import dev.sqlapp.data.schemas.Trigger;

public class Postgres90SqlFactoryRegistry extends PostgresSqlFactoryRegistry {

	public Postgres90SqlFactoryRegistry(Dialect dialect) {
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

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(dev.sqlapp.data.schemas.Domain.class, dev.sqlapp.data.db.sql.SqlType.CREATE,
				PostgresCreateDomainFactory.class);
		registerSqlFactory(ExcludeConstraint.class, SqlType.CREATE, Postgres90CreateExcludeConstraintFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.UniqueConstraint.class, SqlType.CREATE,
				Postgres90CreateUniqueConstraintFactory.class);
		// Trigger
		registerSqlFactory(Trigger.class, SqlType.CREATE, Postgres90CreateTriggerFactory.class);
	}

}
