/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.command.diagnostics;

import dev.sqlapp.data.db.command.exceptions.CommandException;

/** A file of DDL risk diagnostics cannot be read or written. */
public class DdlRiskFileException extends CommandException {
	private static final long serialVersionUID = 1L;

	public DdlRiskFileException(final String message, final Throwable cause) {
		super(message, cause);
	}
}
