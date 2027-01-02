/**
 * Copyright (C) 2027-2027 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-command.
 *
 * sqlapp-command is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-command is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-command.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.command.generator;

import java.io.File;
import java.io.IOException;
import java.util.List;

/**
 * What a load wrote for each generator configuration, in load order. A load is
 * not one transaction: each table is committed when it completes, and rows stay
 * after a later failure. Changes that custom SQL hooks make to other tables are
 * not included.
 *
 * @param entries empty when nothing was started, for example because the
 *                configurations are not valid
 */
public record GeneratorLoadResult(List<Entry> entries) {
	public static final GeneratorLoadResult EMPTY = new GeneratorLoadResult(List.of());

	public GeneratorLoadResult {
		entries = List.copyOf(entries);
	}

	public enum Status {
		NOT_STARTED, RUNNING,
		/** All rows are committed. */
		COMPLETED,
		/** Rows may remain; see {@link Entry#committedRows()}. */
		FAILED
	}

	/**
	 * @param configFile    configuration file, or {@code null}
	 * @param plannedRows   generated rows, or {@code null} when they were not
	 *                      counted
	 * @param committedRows rows that the command inserted and committed, or
	 *                      {@code null} when it does not know them: the driver or
	 *                      insertSql reports no count, a commit failed, or the
	 *                      database has no transactions
	 * @param error         message of the failure, or {@code null}
	 */
	public record Entry(String schemaName, String tableName, String configFile, Status status, Long plannedRows,
			Long committedRows, String error) {
	}

	/** Writes this result as YAML ({@code .yaml}/{@code .yml}) or JSON. */
	public void write(final File file) throws IOException {
		GeneratorPreviewReport.write(this, file);
	}
}
