/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse;

import dev.sqlapp.data.db.dialect.Dialect;

/**
 * ClickHouse dialect entry points. Resolve connections for version validation.
 */
public final class DialectHolder {
	private DialectHolder() {
	}

	public static final Dialect clickhouse2410 = new ClickHouse2410(() -> null);
	public static final Dialect clickhouse248 = new ClickHouse(() -> clickhouse2410);
	public static final Dialect defaultDialect = clickhouse248;
}
