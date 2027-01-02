/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.i.bulk;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.db2.i.Db2I75;
import dev.sqlapp.jdbc.bulk.BulkUpsertExecutor;
import dev.sqlapp.jdbc.bulk.BulkUpsertProvider;

/** IBM i only; LUW and z/OS do not inherit this provider. */
public class Db2IBulkUpsertProvider implements BulkUpsertProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof Db2I75;
	}

	@Override
	public BulkUpsertExecutor create(Dialect dialect) {
		return new Db2IBulkUpsertExecutor(dialect);
	}
}
