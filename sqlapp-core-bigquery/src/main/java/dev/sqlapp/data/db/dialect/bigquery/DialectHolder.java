/*
 * Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-bigquery.
 */
package dev.sqlapp.data.db.dialect.bigquery;

import dev.sqlapp.data.db.dialect.Dialect;

/**
 * Holder for the default BigQuery dialect instance.
 */
public final class DialectHolder {

	private DialectHolder() {
	}

	public static final Dialect defaultDialect = new BigQuery(() -> null);
}
