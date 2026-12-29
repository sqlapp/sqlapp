/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

/**
 * Column rename declarations that cannot be used: a required name is missing,
 * two declarations conflict, or a declaration contradicts the schemas being
 * compared.
 */
public class RenameDeclarationException extends IllegalArgumentException {

	private static final long serialVersionUID = 1L;

	public RenameDeclarationException(final String message) {
		super(message);
	}
}
