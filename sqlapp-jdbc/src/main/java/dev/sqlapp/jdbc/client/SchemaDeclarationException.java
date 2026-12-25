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

import java.util.List;

import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.jdbc.client.SchemaDeclarationResult.Note;

/**
 * A Java schema declaration that cannot be compiled. Every problem that was
 * found is listed, not only the first one.
 */
public class SchemaDeclarationException extends SqlappJdbcException {

	private static final long serialVersionUID = 1L;

	private final List<String> errors;

	private final transient DbCommonObject<?> partialCandidate;

	private final transient List<Note> notes;

	public SchemaDeclarationException(final List<String> errors) {
		this(errors, null, List.of());
	}

	/**
	 * @param partialCandidate the candidate as far as the compiler got, or
	 *                         {@code null}
	 * @param notes            the notes collected until then
	 */
	public SchemaDeclarationException(final List<String> errors, final DbCommonObject<?> partialCandidate,
			final List<Note> notes) {
		super("Invalid Java schema declaration:" + System.lineSeparator() + "  "
				+ String.join(System.lineSeparator() + "  ", errors), (Throwable) null);
		this.errors = List.copyOf(errors);
		this.partialCandidate = partialCandidate;
		this.notes = List.copyOf(notes);
	}

	public List<String> getErrors() {
		return errors;
	}

	/**
	 * The candidate as far as the compiler got, for diagnosis only: it is
	 * incomplete and must not be used as a baseline. {@code null} when there is
	 * none or the exception was deserialized.
	 */
	public DbCommonObject<?> getPartialCandidate() {
		return partialCandidate;
	}

	/** The notes collected before the failure; empty after deserialization. */
	public List<Note> getNotes() {
		return notes == null ? List.of() : notes;
	}
}
