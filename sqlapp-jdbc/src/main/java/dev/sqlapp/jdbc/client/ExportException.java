/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.nio.file.Path;

/**
 * Export failed. A remaining partial file is reported only when cleanup failed.
 */
public final class ExportException extends SqlappJdbcException {
	private static final long serialVersionUID = 1L;
	private final transient Path partialFile;

	ExportException(final Throwable cause, final Path partialFile) {
		super("CSV export failed" + (partialFile == null ? "" : "; partial file remains: " + partialFile), cause);
		this.partialFile = partialFile;
	}

	public Path getPartialFile() {
		return partialFile;
	}
}
