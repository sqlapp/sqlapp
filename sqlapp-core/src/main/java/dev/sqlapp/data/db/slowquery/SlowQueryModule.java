/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.slowquery;

/**
 * Containing database module (for example a stored procedure or function) of a
 * statement.
 *
 * @param schemaName         schema of the module, or {@code null} when
 *                           unresolved
 * @param objectName         name of the module, or {@code null} when unresolved
 * @param unresolvedObjectId database object ID when the module could not be
 *                           resolved (for example after it was dropped), or
 *                           {@code null} when resolved
 */
public record SlowQueryModule(String schemaName, String objectName, String unresolvedObjectId) {

	/**
	 * @return {@code true} when the module name was resolved
	 */
	public boolean resolved() {
		return objectName != null;
	}

	/**
	 * @return human-readable label for console and HTML output
	 */
	public String displayName() {
		if (resolved()) {
			return schemaName != null && !schemaName.isEmpty() ? schemaName + "." + objectName : objectName;
		}
		return unresolvedObjectId != null ? "unresolved(object_id=" + unresolvedObjectId + ")" : "unresolved";
	}
}
