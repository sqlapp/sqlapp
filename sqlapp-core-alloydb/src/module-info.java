/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
module dev.sqlapp.core.alloydb {
	requires java.sql;
	requires dev.sqlapp.core;
	requires dev.sqlapp.core.postgres;
	exports dev.sqlapp.data.db.dialect.alloydb;
	exports dev.sqlapp.data.db.dialect.alloydb.sql;
	exports dev.sqlapp.data.db.dialect.alloydb.metadata;
	exports dev.sqlapp.data.db.dialect.alloydb.resolver;
	provides dev.sqlapp.jdbc.bulk.BulkInsertProvider with
			dev.sqlapp.data.db.dialect.alloydb.bulk.AlloyDBBulkInsertProvider;
	provides dev.sqlapp.jdbc.bulk.BulkUpsertProvider with
			dev.sqlapp.data.db.dialect.alloydb.bulk.AlloyDBBulkUpsertProvider;
	provides dev.sqlapp.jdbc.bulk.SetBasedMigrationSnapshotProvider with
			dev.sqlapp.data.db.dialect.alloydb.bulk.AlloyDBSetBasedMigrationSnapshotProvider;
	provides dev.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver with
			dev.sqlapp.data.db.dialect.alloydb.resolver.AlloyDBDialectResolver;
}
