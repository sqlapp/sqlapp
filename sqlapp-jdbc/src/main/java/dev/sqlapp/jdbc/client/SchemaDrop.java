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

import java.util.Objects;

/**
 * An explicit removal in a {@link SchemaDeclaration}. Removing a Java property
 * or class never drops anything by itself.
 *
 * @param catalog catalog name, or null when the table or sequence name is
 *                unique
 * @param schema  schema name, or null when the table or sequence name is
 *                unique
 * @param table   table name; null for a sequence, which belongs to no table
 * @param kind    what is dropped
 * @param name    name of the dropped column, constraint, index or sequence;
 *                null for a table
 */
public record SchemaDrop(String catalog, String schema, String table, Kind kind, String name) {

	/** Kind of dropped object. */
	public enum Kind {
		TABLE, COLUMN, CONSTRAINT, INDEX,
		/** A schema-level sequence; it has no table. */
		SEQUENCE
	}

	public SchemaDrop {
		Objects.requireNonNull(kind, "kind");
		if (kind == Kind.SEQUENCE) {
			if (table != null) {
				throw new IllegalArgumentException("A sequence drop has no table");
			}
		} else {
			Objects.requireNonNull(table, "table");
		}
		if (kind == Kind.TABLE ? name != null : name == null) {
			throw new IllegalArgumentException(
					kind == Kind.TABLE ? "A table drop has no object name" : "The " + kind + " name is required");
		}
	}

	public static SchemaDrop table(final String table) {
		return new SchemaDrop(null, null, table, Kind.TABLE, null);
	}

	public static SchemaDrop column(final String table, final String column) {
		return new SchemaDrop(null, null, table, Kind.COLUMN, column);
	}

	public static SchemaDrop constraint(final String table, final String constraint) {
		return new SchemaDrop(null, null, table, Kind.CONSTRAINT, constraint);
	}

	public static SchemaDrop index(final String table, final String index) {
		return new SchemaDrop(null, null, table, Kind.INDEX, index);
	}

	/** Drops a sequence, which must not be used by any column any more. */
	public static SchemaDrop sequence(final String sequence) {
		return new SchemaDrop(null, null, null, Kind.SEQUENCE, sequence);
	}

	/** The same drop for a table or sequence of this schema. */
	public SchemaDrop inSchema(final String schemaName) {
		return new SchemaDrop(catalog, schemaName, table, kind, name);
	}

	@Override
	public String toString() {
		final String prefix = "drop " + kind.name().toLowerCase(java.util.Locale.ROOT) + " "
				+ (schema == null ? "" : schema + ".");
		if (kind == Kind.SEQUENCE) {
			return prefix + name;
		}
		return prefix + table + (name == null ? "" : "." + name);
	}
}
