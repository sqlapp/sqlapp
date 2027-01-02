/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse;

import java.util.function.Supplier;
import dev.sqlapp.data.db.dialect.Dialect;

/** ClickHouse 24.10 adds prefix scopes to access grants. */
public class ClickHouse2410 extends ClickHouse {
	private static final long serialVersionUID = 1L;

	protected ClickHouse2410(final Supplier<Dialect> nextVersionDialectSupplier) {
		super(nextVersionDialectSupplier);
	}
}
