/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.model;

import dev.sqlapp.jdbc.transform.MigrationModelPublicationException;

/** OceanBase MySQL-mode publication evidence. */
public final class OceanBaseMySqlModelPublicationException extends MigrationModelPublicationException {
	private static final long serialVersionUID = 1L;

	OceanBaseMySqlModelPublicationException(Outcome outcome, String target, Throwable cause) {
		super("OceanBase MySQL", outcome, target, cause);
	}
}
