/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.databricks.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.databricks.Databricks;
import dev.sqlapp.jdbc.bulk.*;

/** Resolves the Delta staging-table MERGE executor through the common API. */
public class DatabricksBulkUpsertProvider implements BulkUpsertProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof Databricks;
	}

	@Override
	public BulkUpsertExecutor create(Dialect dialect) {
		return new DatabricksBulkUpsertExecutor(dialect);
	}
}
