/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.model;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.saphana.SapHana;
import dev.sqlapp.data.db.dialect.saphana.SapHanaCloud;
import dev.sqlapp.jdbc.transform.MigrationModelExecutor;
import dev.sqlapp.jdbc.transform.MigrationModelExecutorProvider;

/**
 * SAP HANA 2.0 model executor provider (sqlapp Transform). SAP HANA Cloud is
 * not resolved here: its transaction and catalog behavior is not verified.
 */
public class SapHanaMigrationModelExecutorProvider implements MigrationModelExecutorProvider {
	@Override
	public boolean supports(Dialect dialect) {
		return dialect instanceof SapHana && !(dialect instanceof SapHanaCloud)
				&& "SAP HANA".equals(dialect.getProductName());
	}

	@Override
	public MigrationModelExecutor create(Dialect dialect) {
		return new SapHanaMigrationModelExecutor(dialect);
	}
}
