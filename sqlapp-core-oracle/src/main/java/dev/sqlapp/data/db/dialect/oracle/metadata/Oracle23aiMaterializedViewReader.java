/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.db.metadata.IndexReader;

/** Oracle 23ai materialized views with current column and index metadata. */
public class Oracle23aiMaterializedViewReader extends Oracle10gMaterializedViewReader {
	protected Oracle23aiMaterializedViewReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new Oracle23aiColumnReader(getDialect());
	}

	@Override
	protected IndexReader newIndexReader() {
		return new Oracle23aiIndexReader(getDialect());
	}
}
