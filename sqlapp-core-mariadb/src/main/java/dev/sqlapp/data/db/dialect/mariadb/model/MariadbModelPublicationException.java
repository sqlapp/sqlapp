/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.model;

import dev.sqlapp.jdbc.transform.MigrationModelPublicationException;

/** MariaDB publication outcomes, without driver messages or row values. */
public final class MariadbModelPublicationException extends MigrationModelPublicationException {
	private static final long serialVersionUID = 1L;

	MariadbModelPublicationException(Outcome outcome, String target, Throwable cause) {
		super("MariaDB", outcome, target, cause);
	}
}
