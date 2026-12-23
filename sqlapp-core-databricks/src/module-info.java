/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
module dev.sqlapp.core.databricks {
	requires java.xml;
	requires java.sql;
	requires dev.sqlapp.core;

	exports dev.sqlapp.data.db.dialect.databricks;
	exports dev.sqlapp.data.db.dialect.databricks.bulk;
	exports dev.sqlapp.data.db.dialect.databricks.metadata;
	exports dev.sqlapp.data.db.dialect.databricks.resolver;
	exports dev.sqlapp.data.db.dialect.databricks.util;
	exports dev.sqlapp.data.db.dialect.databricks.sql to dev.sqlapp.core;
	provides dev.sqlapp.data.db.dialect.resolver.ProductNameDialectResolver with
		dev.sqlapp.data.db.dialect.databricks.resolver.DatabricksDialectResolver;
	provides dev.sqlapp.jdbc.bulk.BulkInsertProvider with
		dev.sqlapp.data.db.dialect.databricks.bulk.DatabricksBulkInsertProvider;
	provides dev.sqlapp.jdbc.bulk.BulkUpsertProvider with
		dev.sqlapp.data.db.dialect.databricks.bulk.DatabricksBulkUpsertProvider;
}
