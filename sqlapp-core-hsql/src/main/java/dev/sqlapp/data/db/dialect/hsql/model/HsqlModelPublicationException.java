/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hsql.model;

import dev.sqlapp.jdbc.transform.MigrationModelPublicationException;

/** Publication evidence without row values or driver messages. */
public final class HsqlModelPublicationException extends MigrationModelPublicationException {
	private static final long serialVersionUID = 1L;

	HsqlModelPublicationException(Outcome outcome, String target, Throwable cause) {
		super("HSQLDB", outcome, target, cause);
	}
}
