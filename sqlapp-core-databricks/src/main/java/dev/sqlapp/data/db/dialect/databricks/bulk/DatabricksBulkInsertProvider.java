/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.databricks.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.databricks.Databricks;
import dev.sqlapp.jdbc.bulk.*;

/**
 * Uses bounded native multirow INSERT with the shared exact binders.
 */
public class DatabricksBulkInsertProvider implements BulkInsertProvider {
	@Override
	public boolean supports(Dialect d) {
		return d instanceof Databricks;
	}

	@Override
	public BulkInsertExecutor create(Dialect d) {
		return new DatabricksBulkInsertExecutor(d);
	}
}
