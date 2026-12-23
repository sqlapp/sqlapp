/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-mysql.
 *
 * sqlapp-core-mysql is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by the
 * Free Software Foundation, either version 3 of the License, or (at your
 * option) any later version.
 *
 * sqlapp-core-mysql is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Lesser General Public License
 * for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-mysql. If not, see
 * &lt;http://www.gnu.org/licenses/&gt;.
 */

module dev.sqlapp.core.mysql {
	requires java.xml;
	requires java.sql;
	requires dev.sqlapp.core;

	exports dev.sqlapp.data.db.dialect.mysql;
	exports dev.sqlapp.data.db.dialect.mysql.bulk;
	exports dev.sqlapp.data.db.dialect.mysql.model;
	exports dev.sqlapp.data.db.dialect.mysql.metadata;
	exports dev.sqlapp.data.db.dialect.mysql.resolver;
	exports dev.sqlapp.data.db.dialect.mysql.sql to dev.sqlapp.core;
	provides dev.sqlapp.jdbc.bulk.MigrationModelExecutorProvider with
		dev.sqlapp.data.db.dialect.mysql.model.MySqlMigrationModelExecutorProvider;
	provides dev.sqlapp.jdbc.bulk.BulkInsertProvider with
			dev.sqlapp.data.db.dialect.mysql.bulk.MySqlBulkInsertProvider;
	provides dev.sqlapp.jdbc.bulk.BulkUpsertProvider with
		dev.sqlapp.data.db.dialect.mysql.bulk.MySqlBulkUpsertProvider;
	provides dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider with
		dev.sqlapp.data.db.dialect.mysql.bulk.MySqlGeneratedKeyCounterProvider;
	provides dev.sqlapp.jdbc.bulk.SetBasedMigrationSnapshotProvider with
		dev.sqlapp.data.db.dialect.mysql.bulk.MySqlSetBasedMigrationSnapshotProvider;
}
