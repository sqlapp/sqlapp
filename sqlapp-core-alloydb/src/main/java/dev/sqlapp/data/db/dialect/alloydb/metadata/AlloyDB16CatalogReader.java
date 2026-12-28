/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.alloydb.metadata;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.*;
import dev.sqlapp.data.db.metadata.*;

/** PostgreSQL 16 readers with AlloyDB index metadata. */
public class AlloyDB16CatalogReader extends Postgres160CatalogReader {
	public AlloyDB16CatalogReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SchemaReader newSchemaReader() {
		return new Postgres160SchemaReader(getDialect()) {
			@Override
			protected TableReader newTableReader() {
				return new Postgres130TableReader(getDialect()) {
					@Override
					protected IndexReader newIndexReader() {
						return new AlloyDBIndexReader(getDialect());
					}
				};
			}
		};
	}

	@Override
	protected void setCommonAfter(java.sql.Connection connection, dev.sqlapp.data.schemas.Catalog catalog) {
		super.setCommonAfter(connection, catalog);
		dev.sqlapp.data.db.dialect.alloydb.AlloyDBColumnarConfiguration.read(catalog);
	}

}
