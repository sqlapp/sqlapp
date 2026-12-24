/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-informix.
 *
 * sqlapp-core-informix is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-informix is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-informix.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

module dev.sqlapp.core.informix {
	requires java.xml;
	requires java.sql;
	requires dev.sqlapp.core;
	exports dev.sqlapp.data.db.dialect.informix;
	exports dev.sqlapp.data.db.dialect.informix.bulk;
	exports dev.sqlapp.data.db.dialect.informix.model;
	exports dev.sqlapp.data.db.dialect.informix.partition;
//	exports dev.sqlapp.data.db.dialect.informix.metadata;
	exports dev.sqlapp.data.db.dialect.informix.resolver;
	provides dev.sqlapp.jdbc.bulk.MigrationModelExecutorProvider
		with dev.sqlapp.data.db.dialect.informix.model.InformixMigrationModelExecutorProvider;
	provides dev.sqlapp.jdbc.bulk.BulkInsertProvider
		with dev.sqlapp.data.db.dialect.informix.bulk.InformixBulkInsertProvider;
	provides dev.sqlapp.jdbc.bulk.BulkUpsertProvider
		with dev.sqlapp.data.db.dialect.informix.bulk.InformixBulkUpsertProvider;
	provides dev.sqlapp.jdbc.bulk.SetBasedMigrationSnapshotProvider
		with dev.sqlapp.data.db.dialect.informix.bulk.InformixSetBasedMigrationSnapshotProvider;
	provides dev.sqlapp.jdbc.bulk.AtomicTableReplacementProvider
		with dev.sqlapp.data.db.dialect.informix.bulk.InformixAtomicTableReplacementProvider;
}
