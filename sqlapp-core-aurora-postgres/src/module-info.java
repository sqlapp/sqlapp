/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
module dev.sqlapp.core.aurora.postgres {
	requires java.sql;
	requires dev.sqlapp.core;
	requires dev.sqlapp.core.postgres;
	exports dev.sqlapp.data.db.dialect.aurora.postgres;
	exports dev.sqlapp.data.db.dialect.aurora.postgres.resolver;
	provides dev.sqlapp.jdbc.bulk.BulkInsertProvider with dev.sqlapp.data.db.dialect.aurora.postgres.bulk.AuroraBulkInsertProvider;
	provides dev.sqlapp.jdbc.bulk.BulkUpsertProvider with dev.sqlapp.data.db.dialect.aurora.postgres.bulk.AuroraBulkUpsertProvider;
	provides dev.sqlapp.jdbc.bulk.SetBasedMigrationSnapshotProvider with dev.sqlapp.data.db.dialect.aurora.postgres.bulk.AuroraSetBasedMigrationSnapshotProvider;
	provides dev.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver with dev.sqlapp.data.db.dialect.aurora.postgres.resolver.AuroraDialectResolver;
}
