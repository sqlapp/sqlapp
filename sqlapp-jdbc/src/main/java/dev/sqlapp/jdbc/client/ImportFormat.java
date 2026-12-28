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

/** File format of an import. */
public enum ImportFormat {
	/**
	 * Comma-separated values. An empty field is NULL and {@code ""} is an empty
	 * string.
	 */
	CSV(',', true),
	/**
	 * Tab-separated values. An empty field is NULL. {@code \t}, {@code \n},
	 * {@code \r} and {@code \\} in a field are escapes, as in files written by
	 * sqlapp.
	 */
	TSV('\t', false),
	/** Streaming Office Open XML workbook (.xlsx); legacy .xls is not supported. */
	XLSX('\0', false),
	/** One flat JSON object per physical line. */
	JSONL('\0', false),
	/** A single YAML sequence of flat mappings. */
	YAML('\0', false),
	/** Typed, flat local Parquet records. */
	PARQUET('\0', false);

	private final char delimiter;
	private final boolean quoted;

	ImportFormat(final char delimiter, final boolean quoted) {
		this.delimiter = delimiter;
		this.quoted = quoted;
	}

	char delimiter() {
		return delimiter;
	}

	boolean quoted() {
		return quoted;
	}
}
