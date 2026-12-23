/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-db2.
 *
 * sqlapp-core-db2 is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-db2 is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-db2.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

module dev.sqlapp.core.db2mod {
	requires java.xml;
	requires java.sql;
	requires transitive dev.sqlapp.core;

	exports dev.sqlapp.data.db.dialect.db2;
	exports dev.sqlapp.data.db.dialect.db2.bulk;
	exports dev.sqlapp.data.db.dialect.db2.common;
	exports dev.sqlapp.data.db.dialect.db2.common.metadata;
	exports dev.sqlapp.data.db.dialect.db2.metadata;
	exports dev.sqlapp.data.db.dialect.db2.model;
	exports dev.sqlapp.data.db.dialect.db2.resolver;
	exports dev.sqlapp.data.db.dialect.db2.sql;
	exports dev.sqlapp.data.db.dialect.db2.util;
	provides dev.sqlapp.jdbc.bulk.BulkInsertProvider with
			dev.sqlapp.data.db.dialect.db2.bulk.Db2BulkInsertProvider;
	provides dev.sqlapp.jdbc.bulk.BulkUpsertProvider with
		dev.sqlapp.data.db.dialect.db2.bulk.Db2BulkUpsertProvider;
	provides dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider with
		dev.sqlapp.data.db.dialect.db2.bulk.Db2GeneratedKeyCounterProvider;
	provides dev.sqlapp.jdbc.bulk.MigrationModelExecutorProvider with
		dev.sqlapp.data.db.dialect.db2.model.Db2MigrationModelExecutorProvider;
	provides dev.sqlapp.jdbc.bulk.SetBasedMigrationSnapshotProvider with
		dev.sqlapp.data.db.dialect.db2.bulk.Db2SetBasedMigrationSnapshotProvider;
}
