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
import java.util.Objects;
import java.util.Optional;

/**
 * The database objects that Java schema declarations manage. It is kept apart
 * from the current classes, so that removing a class or a property does not
 * silently lose or drop the objects it declared: pass the scope returned by one
 * {@link SchemaDeclaration#compile} to the next one.
 */
public record ManagedScope(List<ManagedTable> tables, List<ManagedSequence> sequences) {

	/** No managed objects. */
	public static final ManagedScope EMPTY = new ManagedScope(List.of(), List.of());

	public ManagedScope {
		tables = List.copyOf(tables);
		sequences = List.copyOf(sequences);
	}

	/** Managed tables and no managed sequences. */
	public ManagedScope(final List<ManagedTable> tables) {
		this(tables, List.of());
	}

	/**
	 * A managed schema-level sequence, managed because a Bean declares it with
	 * {@link DbSequence}. A column that only uses a sequence does not make it
	 * managed.
	 */
	public record ManagedSequence(String catalog, String schema, String name) {

		public ManagedSequence {
			Objects.requireNonNull(name, "name");
		}

		/** The qualified name, for messages. */
		public String displayName() {
			return (catalog == null ? "" : catalog + ".") + (schema == null ? "" : schema + ".") + name;
		}

		boolean isFor(final dev.sqlapp.data.schemas.Sequence sequence) {
			return Objects.equals(catalog, sequence.getCatalogName())
					&& Objects.equals(schema, sequence.getSchemaName()) && name.equals(sequence.getName());
		}
	}

	/**
	 * A managed table and the names of its managed columns, constraints and
	 * indexes. Objects of the table that are not listed are not managed.
	 */
	public record ManagedTable(String catalog, String schema, String name, List<String> columns,
			List<String> constraints, List<String> indexes) {

		public ManagedTable {
			Objects.requireNonNull(name, "name");
			columns = List.copyOf(columns);
			constraints = List.copyOf(constraints);
			indexes = List.copyOf(indexes);
		}

		/** The qualified name, for messages. */
		public String displayName() {
			return (catalog == null ? "" : catalog + ".") + (schema == null ? "" : schema + ".") + name;
		}

		boolean isFor(final dev.sqlapp.data.schemas.Table table) {
			return Objects.equals(catalog, table.getCatalogName()) && Objects.equals(schema, table.getSchemaName())
					&& name.equals(table.getName());
		}
	}

	Optional<ManagedTable> find(final dev.sqlapp.data.schemas.Table table) {
		return tables.stream().filter(t -> t.isFor(table)).findFirst();
	}

	boolean manages(final dev.sqlapp.data.schemas.Sequence sequence) {
		return sequences.stream().anyMatch(s -> s.isFor(sequence));
	}
}
