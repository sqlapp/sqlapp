/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

/** The file has errors, so nothing was written. */
public class ImportValidationException extends ImportException {

	private static final long serialVersionUID = 1L;

	private static final int SHOWN = 5;

	private final transient ImportReport report;

	ImportValidationException(final ImportReport report) {
		super(message(report), Reason.VALIDATION, null, null);
		this.report = report;
	}

	private static String message(final ImportReport report) {
		final StringBuilder builder = new StringBuilder("Nothing was written. ").append(report);
		report.getErrors().stream().limit(SHOWN).forEach(error -> builder.append("\n  ").append(error));
		if (report.getErrors().size() > SHOWN) {
			builder.append("\n  ... ").append(report.getErrors().size() - SHOWN).append(" more");
		}
		return builder.toString();
	}

	/** All recorded errors; null after serialization. */
	public ImportReport getReport() {
		return report;
	}
}
