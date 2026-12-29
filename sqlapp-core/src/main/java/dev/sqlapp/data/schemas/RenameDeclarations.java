/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.schemas;

import java.util.Objects;

/**
 * The declared renames of one declaration file.
 *
 * @param tables  table renames
 * @param columns column renames; each names its table by the name before or
 *                after the change
 */
public record RenameDeclarations(TableRenameDeclarations tables, ColumnRenameDeclarations columns) {

	/**
	 * @throws RenameDeclarationException when two column renames conflict once the
	 *                                    tables are renamed
	 */
	public RenameDeclarations {
		Objects.requireNonNull(tables, "tables");
		Objects.requireNonNull(columns, "columns");
		tables.resolve(columns);
	}
}
