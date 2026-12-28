/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-virtica.
 */
package dev.sqlapp.data.db.dialect.vertica;

import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.vertica.metadata.Vertica12_0_4CatalogReader;
import dev.sqlapp.data.db.metadata.CatalogReader;

/** Vertica 12.0.4. */
public class Vertica12_0_4 extends Vertica11_1_1 {

	private static final long serialVersionUID = 1L;

	protected Vertica12_0_4(Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}

	@Override
	public CatalogReader getCatalogReader() {
		return new Vertica12_0_4CatalogReader(this);
	}
}
