/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.sybase;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.NativeUpsertStrategy;

/**
 * SAP ASE 15.7 and later (adds {@code MERGE}).
 */
public class Sybase15_7 extends Sybase {
	private static final long serialVersionUID = 1L;

	protected Sybase15_7(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	@Override
	public boolean supportsMerge() {
		return true;
	}

	@Override
	public NativeUpsertStrategy getNativeUpsertStrategy() {
		return NativeUpsertStrategy.MERGE_STATEMENT;
	}
}
