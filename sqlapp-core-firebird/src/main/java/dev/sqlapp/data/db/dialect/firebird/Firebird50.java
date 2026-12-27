/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-firebird.
 */
package dev.sqlapp.data.db.dialect.firebird;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.firebird.metadata.Firebird50CatalogReader;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/** Firebird 5.0 dialect. */
public class Firebird50 extends Firebird40 {

	private static final long serialVersionUID = 1L;

	protected Firebird50(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	/** Row purge, where a partial index does not count for the expiry column. */
	@Override
	public dev.sqlapp.data.db.maintenance.purge.RowPurgeSupport createRowPurgeSupport() {
		return new dev.sqlapp.data.db.dialect.firebird.purge.FirebirdRowPurgeSupport(this, true);
	}

	@Override
	public CatalogReader getCatalogReader() {
		return new Firebird50CatalogReader(this);
	}

	@Override
	public boolean supportsInsertReturningResultSet() {
		return true;
	}

	@Override
	public String handleInsertReturningSql(final Table table, final Column identityColumn, final String sql) {
		return sql + "\nRETURNING " + getObjectFullName(identityColumn.getName());
	}

	/** The limit of one list since Firebird 5.0. */
	@Override
	public int getMaxInListSize() {
		return 65535;
	}
}
