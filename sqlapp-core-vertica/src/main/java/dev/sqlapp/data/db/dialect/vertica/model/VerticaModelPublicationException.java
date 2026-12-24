/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.vertica.model;

import dev.sqlapp.jdbc.transform.MigrationModelPublicationException;

/** A Vertica model publication whose outcome needs review before a retry. */
public final class VerticaModelPublicationException extends MigrationModelPublicationException {
	private static final long serialVersionUID = 1L;

	VerticaModelPublicationException(Outcome outcome, String target, Throwable cause) {
		super("Vertica", outcome, target, cause);
	}
}
