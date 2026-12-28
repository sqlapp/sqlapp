/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.exceptions;

/**
 * SQL解析例外
 * 
 * @author SATOH
 *
 */
public class SqlParseException extends SqlappException {

	/**
	 * serialVersionUID
	 */
	private static final long serialVersionUID = -9041345051937881992L;

	private final int line;
	private final int column;
	private final int openerLine;
	private final int openerColumn;

	public SqlParseException(final String message) {
		this(message, 0, 0, 0, 0, null);
	}

	public SqlParseException(final String message, final Throwable cause) {
		this(message, 0, 0, 0, 0, cause);
	}

	public SqlParseException(final String message, final int line, final int column) {
		this(message, line, column, 0, 0, null);
	}

	public SqlParseException(final String message, final int line, final int column, final Throwable cause) {
		this(message, line, column, 0, 0, cause);
	}

	public SqlParseException(final String message, final int line, final int column,
			final int openerLine, final int openerColumn, final Throwable cause) {
		super(formatMessage(message, line, column, openerLine, openerColumn), cause);
		this.line = line;
		this.column = column;
		this.openerLine = openerLine;
		this.openerColumn = openerColumn;
	}

	private static String formatMessage(final String message, final int line, final int column,
			final int openerLine, final int openerColumn) {
		if (line <= 0) {
			return message;
		}
		final StringBuilder sb = new StringBuilder(message);
		sb.append(" (line ").append(line).append(", column ").append(column);
		if (openerLine > 0) {
			sb.append("; opened at line ").append(openerLine).append(", column ").append(openerColumn);
		}
		sb.append(')');
		return sb.toString();
	}

	/** 1-based line number of the offending token, or 0 if unavailable. */
	public int getLine() {
		return line;
	}

	/** 1-based column number of the offending token, or 0 if unavailable. */
	public int getColumn() {
		return column;
	}

	/** 1-based line number of the matching block opener, or 0 if not applicable. */
	public int getOpenerLine() {
		return openerLine;
	}

	/** 1-based column number of the matching block opener, or 0 if not applicable. */
	public int getOpenerColumn() {
		return openerColumn;
	}
}
