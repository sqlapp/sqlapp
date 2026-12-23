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

module dev.sqlapp.core.postgres {
	requires java.xml;
	requires java.sql;
	requires dev.sqlapp.core;
	exports dev.sqlapp.data.db.dialect.postgres.model;
	provides dev.sqlapp.jdbc.bulk.MigrationModelExecutorProvider with
		dev.sqlapp.data.db.dialect.postgres.model.PostgresMigrationModelExecutorProvider;
	exports dev.sqlapp.data.db.dialect.postgres;
	exports dev.sqlapp.data.db.dialect.postgres.metadata;
	exports dev.sqlapp.data.db.dialect.postgres.resolver;
	provides dev.sqlapp.jdbc.bulk.BulkInsertProvider with
			dev.sqlapp.data.db.dialect.postgres.bulk.PostgresBulkInsertProvider;
	provides dev.sqlapp.jdbc.bulk.BulkUpsertProvider with
		dev.sqlapp.data.db.dialect.postgres.bulk.PostgresBulkUpsertProvider;
	provides dev.sqlapp.jdbc.bulk.GeneratedKeyCounterProvider with
		dev.sqlapp.data.db.dialect.postgres.bulk.PostgresGeneratedKeyCounterProvider;
	provides dev.sqlapp.jdbc.bulk.SetBasedMigrationSnapshotProvider with
		dev.sqlapp.data.db.dialect.postgres.bulk.PostgresSetBasedMigrationSnapshotProvider;
}
