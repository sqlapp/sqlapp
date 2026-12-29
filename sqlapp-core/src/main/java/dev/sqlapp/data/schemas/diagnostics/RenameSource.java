/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas.diagnostics;

/** Why the schema diff treated a column or table pair as a rename. */
public enum RenameSource {
	/**
	 * Declared in the rename declarations (renameDetection EXPLICIT).
	 */
	DECLARED,
	/** Inferred from the column positions (renameDetection INFER). */
	INFERRED
}
