module dev.sqlapp.core.cockroach {
	requires java.sql;
	requires dev.sqlapp.core;
	requires dev.sqlapp.core.postgres;
	exports dev.sqlapp.data.db.dialect.cockroach;
	exports dev.sqlapp.data.db.dialect.cockroach.resolver;
	provides dev.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver with dev.sqlapp.data.db.dialect.cockroach.resolver.CockroachDialectResolver;
	provides dev.sqlapp.jdbc.bulk.BulkInsertProvider with dev.sqlapp.data.db.dialect.cockroach.bulk.CockroachBulkInsertProvider;
	provides dev.sqlapp.jdbc.bulk.BulkUpsertProvider with dev.sqlapp.data.db.dialect.cockroach.bulk.CockroachBulkUpsertProvider;
}
