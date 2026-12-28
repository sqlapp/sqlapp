/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.edb.oracle.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres140SchemaReader;
import dev.sqlapp.data.db.metadata.FunctionReader;

/** Uses the nearest compatible schema reader and preserves SPL definitions. */
public class EdbOracle14SchemaReader extends Postgres140SchemaReader {
	protected EdbOracle14SchemaReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected FunctionReader newFunctionReader() {
		return new EdbOracleFunctionReader(getDialect());
	}

	@Override
	protected dev.sqlapp.data.db.metadata.PackageReader newPackageReader() {
		return new EdbOraclePackageReader(getDialect());
	}

	@Override
	protected dev.sqlapp.data.db.metadata.PackageBodyReader newPackageBodyReader() {
		return new EdbOraclePackageBodyReader(getDialect());
	}

	@Override
	protected dev.sqlapp.data.db.metadata.SynonymReader newSynonymReader() {
		return new EdbOracleSynonymReader(getDialect());
	}

	@Override
	protected dev.sqlapp.data.db.metadata.DbLinkReader newDbLinkReader() {
		return new EdbOracleDbLinkReader(getDialect());
	}

}
