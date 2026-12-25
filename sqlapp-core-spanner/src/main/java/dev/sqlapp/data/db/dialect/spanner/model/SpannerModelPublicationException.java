/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.spanner.model;

import dev.sqlapp.jdbc.transform.MigrationModelPublicationException;

/**
 * A Cloud Spanner model publication whose outcome needs review before a retry.
 */
public final class SpannerModelPublicationException extends MigrationModelPublicationException {
	private static final long serialVersionUID = 1L;

	SpannerModelPublicationException(Outcome outcome, String target, Throwable cause) {
		super("Cloud Spanner", outcome, target, cause);
	}
}
