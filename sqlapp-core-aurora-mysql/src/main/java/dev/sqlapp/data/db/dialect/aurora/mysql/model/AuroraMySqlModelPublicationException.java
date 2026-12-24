/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.aurora.mysql.model;

import dev.sqlapp.jdbc.transform.MigrationModelPublicationException;

/**
 * Aurora publication evidence; does not imply transparent failover or retry.
 */
public final class AuroraMySqlModelPublicationException extends MigrationModelPublicationException {
	private static final long serialVersionUID = 1L;

	AuroraMySqlModelPublicationException(Outcome outcome, String target, Throwable cause) {
		super("Aurora MySQL", outcome, target, cause);
	}
}
