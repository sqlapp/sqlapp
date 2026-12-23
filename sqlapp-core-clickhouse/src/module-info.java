/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
module dev.sqlapp.core.clickhouse {
	requires java.sql;
	requires java.xml;
	requires dev.sqlapp.core;
	exports dev.sqlapp.data.db.dialect.clickhouse;
	exports dev.sqlapp.data.db.dialect.clickhouse.metadata;
	exports dev.sqlapp.data.db.dialect.clickhouse.resolver;
	exports dev.sqlapp.data.db.dialect.clickhouse.util;
	exports dev.sqlapp.data.db.dialect.clickhouse.bulk;
	exports dev.sqlapp.data.db.dialect.clickhouse.model;
	exports dev.sqlapp.data.db.dialect.clickhouse.sql to dev.sqlapp.core;
	provides dev.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver with
		dev.sqlapp.data.db.dialect.clickhouse.resolver.ClickHouseDialectResolver;
	provides dev.sqlapp.jdbc.bulk.BulkInsertProvider with
		dev.sqlapp.data.db.dialect.clickhouse.bulk.ClickHouseBulkInsertProvider;
	provides dev.sqlapp.jdbc.bulk.TablePublicationProvider with
		dev.sqlapp.data.db.dialect.clickhouse.bulk.ClickHouseTablePublicationProvider;
	provides dev.sqlapp.jdbc.bulk.MigrationModelExecutorProvider with
		dev.sqlapp.data.db.dialect.clickhouse.model.ClickHouseMigrationModelExecutorProvider;
}
