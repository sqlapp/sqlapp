/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-saphana.
 */
package dev.sqlapp.data.db.dialect.saphana;

import java.util.function.Supplier;

import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.saphana.sql.SapHanaCloudSqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;

/**
 * SAP HANA Cloud (database major version 4).
 */
public class SapHanaCloud extends SapHana {

	private static final long serialVersionUID = 1L;

	protected SapHanaCloud(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	@Override
	protected void registerDataType() {
		super.registerDataType();
		getDbDataTypes().addJsonType(type -> {
		});
		getDbDataTypes().addVector();
		getDbDataTypes().getDbTypeStrict(DataType.VECTOR)
				.addPetternColumnTypeMatcher("REAL_VECTOR(?:\\s*\\(\\s*\\d+\\s*\\))?");
	}

	@Override
	public SqlFactoryRegistry createSqlFactoryRegistry() {
		return new SapHanaCloudSqlFactoryRegistry(this);
	}

	/** Not verified on a HANA Cloud tenant, so the reader of the platform is not inherited. */
	@Override
	public dev.sqlapp.data.db.slowquery.SlowQueryReader createSlowQueryReader() {
		return null;
	}
}
