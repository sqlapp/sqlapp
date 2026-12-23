/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-hsql.
 *
 * sqlapp-core-hsql is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hsql is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hsql.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

module dev.sqlapp.core.hsql {
	requires java.xml;
	requires java.sql;
	requires org.hsqldb;
	requires dev.sqlapp.core;

	exports dev.sqlapp.data.db.dialect.hsql;
	exports dev.sqlapp.data.db.dialect.hsql.metadata;
	exports dev.sqlapp.data.db.dialect.hsql.resolver;
	exports dev.sqlapp.data.db.dialect.hsql.bulk;
	exports dev.sqlapp.data.db.dialect.hsql.sql to dev.sqlapp.core;
	provides dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider with
		dev.sqlapp.data.db.dialect.hsql.bulk.HsqlGeneratedKeyCounterProvider;
	provides dev.sqlapp.jdbc.bulk.SetBasedMigrationSnapshotProvider with
		dev.sqlapp.data.db.dialect.hsql.bulk.HsqlSetBasedMigrationSnapshotProvider;
}
