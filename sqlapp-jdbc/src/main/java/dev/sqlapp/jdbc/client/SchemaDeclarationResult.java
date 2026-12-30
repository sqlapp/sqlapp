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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.schemas.DbCommonObject;

/**
 * The result of compiling a {@link SchemaDeclaration}. Nothing has been written
 * or executed: compare the candidate with the baseline using the existing
 * schema diff, review the SQL and apply it as a versioned migration.
 *
 * @param candidate    the desired schema, of the same kind as the baseline (a
 *                     Catalog without one); the baseline itself is unchanged
 * @param managedScope the scope to keep for the next run
 * @param tables       the table that each declared type resolved to, in
 *                     declaration order
 * @param notes        what was kept, replaced or ignored and why
 */
public record SchemaDeclarationResult(DbCommonObject<?> candidate, ManagedScope managedScope,
		List<DeclaredTable> tables, List<Note> notes) {

	public SchemaDeclarationResult {
		tables = List.copyOf(tables);
		notes = List.copyOf(notes);
	}

	/** Resolved policies for the shared maintenance planner; no DDL is executed. */
	public List<dev.sqlapp.data.db.maintenance.partition.PartitionPolicy> partitionPolicies() {
		return EntityPartitionPolicies.resolve(tables);
	}

	/**
	 * The resolved identity of a declared type.
	 *
	 * @param columns column names by property name, in property order
	 */
	public record DeclaredTable(Class<?> type, String catalog, String schema, String name,
			Map<String, String> columns) {
		public DeclaredTable {
			columns = Collections.unmodifiableMap(new LinkedHashMap<>(columns));
		}
	}

	/** Reason of a {@link Note}. */
	public enum Code {
		/** A virtual FK lacked a supporting index; one was generated. */
		VIRTUAL_FOREIGN_KEY_INDEX_CREATED,
		/** Java does not state something that differs from the existing column. */
		KEPT_FROM_BASELINE,
		/** A managed object is no longer declared; it is kept and stays managed. */
		NO_LONGER_DECLARED,
		/** A managed object is not in the baseline any more and left the scope. */
		NO_LONGER_EXISTS,
		/** The object of a drop is not in the baseline. */
		DROP_ALREADY_APPLIED,
		/** An object is dropped, by request or in the complete scope. */
		DROPPED,
		/** A declared table has no primary key. */
		NO_PRIMARY_KEY,
		/** An existing object was replaced by the supplemental Schema. */
		REPLACED_BY_SUPPLEMENT,
		/** A column rename declaration was not needed. */
		RENAME_NOT_APPLIED,
		/**
		 * A declared SQL expression, such as a CHECK condition, is kept as written; the
		 * author is responsible for its column names and quoting.
		 */
		EXPRESSION_AS_WRITTEN,
		/**
		 * A table with renamed columns has CHECK conditions or index predicates whose
		 * text the renames do not rewrite; review them by hand.
		 */
		EXPRESSION_ON_RENAMED_TABLE,
		/**
		 * A managed SQL expression of a declaration candidate baseline changes; the SQL
		 * replaces its object.
		 */
		EXPRESSION_REPLACED, SEQUENCE_DATABASE_DEFAULTS, SEQUENCE_START_KEPT,
		/**
		 * An audit property has {@link AuditSource#DATABASE}: the database must set the
		 * column with a default or trigger, which the declaration does not create.
		 */
		DATABASE_AUDIT_VALUE
	}

	/** One remark about the named object. */
	public record Note(Code code, String object, String message) {
		@Override
		public String toString() {
			return code + " " + object + ": " + message;
		}
	}
}
