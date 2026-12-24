/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oracle.model;

import dev.sqlapp.jdbc.transform.MigrationModelPublicationException;

/** Oracle per-model publication evidence, without driver row values. */
public final class OracleModelPublicationException extends MigrationModelPublicationException {
	private static final long serialVersionUID = 1L;

	OracleModelPublicationException(Outcome outcome, String target, Throwable cause) {
		super("Oracle", outcome, target, cause);
	}
}
