module dev.sqlapp.core.yugabyte {
	requires java.sql;
	requires dev.sqlapp.core;
	requires dev.sqlapp.core.postgres;
	exports dev.sqlapp.data.db.dialect.yugabyte;
	exports dev.sqlapp.data.db.dialect.yugabyte.resolver;
	provides dev.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver with
			dev.sqlapp.data.db.dialect.yugabyte.resolver.YugabyteDialectResolver;
	provides dev.sqlapp.jdbc.bulk.BulkInsertProvider with
			dev.sqlapp.data.db.dialect.yugabyte.bulk.YugabyteBulkInsertProvider;
	provides dev.sqlapp.jdbc.bulk.BulkUpsertProvider with
			dev.sqlapp.data.db.dialect.yugabyte.bulk.YugabyteBulkUpsertProvider;
}
