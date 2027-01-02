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

public class Oracle10gSqlFactoryRegistry extends OracleSqlFactoryRegistry {

	public Oracle10gSqlFactoryRegistry(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void initializeAllSqls() {
		super.initializeAllSqls();
		registerSqlFactory(dev.sqlapp.data.schemas.RoutinePrivilege.class, dev.sqlapp.data.db.sql.SqlType.GRANT,
				OracleGrantRoutinePrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.RoutinePrivilege.class, dev.sqlapp.data.db.sql.SqlType.REVOKE,
				OracleRevokeRoutinePrivilegeFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Table.class, dev.sqlapp.data.db.sql.SqlType.ANALYZE,
				OracleAnalyzeTableFactory.class);
		registerSqlFactory(dev.sqlapp.data.schemas.Table.class, dev.sqlapp.data.db.sql.SqlType.OPTIMIZE,
				OracleOptimizeTableFactory.class);
		for (var type : new dev.sqlapp.data.db.sql.SqlType[] { dev.sqlapp.data.db.sql.SqlType.CREATE,
				dev.sqlapp.data.db.sql.SqlType.ALTER, dev.sqlapp.data.db.sql.SqlType.DROP })
			registerSqlFactory(dev.sqlapp.data.schemas.Event.class, type, OracleSchedulerJobSqlFactory.class);
	}
}
