/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.model;

import dev.sqlapp.jdbc.transform.MigrationModelPublicationException;

/** TiDB publication outcome retained for reconciliation and reports. */
public final class TiDbModelPublicationException extends MigrationModelPublicationException {
	public TiDbModelPublicationException(Outcome outcome, String target, Throwable cause) {
		super("TiDB", outcome, target, cause);
	}
}
