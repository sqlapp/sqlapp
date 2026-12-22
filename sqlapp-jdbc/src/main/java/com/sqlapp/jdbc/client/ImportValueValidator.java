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

package com.sqlapp.jdbc.client;

import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Optional per-value validator SPI for {@link FileImport}.
 * <p>
 * Runs only during the pre-write validation pass, after Schema type conversion
 * and Schema validation succeed for a cell. Never runs during the write pass.
 * </p>
 *
 * @see BeanValidation
 */
public interface ImportValueValidator {

	/**
	 * Opens a validation session for one import validation pass. Unsupported
	 * constraints are checked and refused here before any row is read. Any
	 * {@link RuntimeException} thrown by a custom implementation is wrapped in
	 * {@link ImportException} ({@link ImportException.Reason#UNSUPPORTED}).
	 */
	Session open(Context context);

	/** Entity and property metadata for the validation pass. */
	record Context(Class<?> entityType, ImportOperation operation, Map<String, Class<?>> propertyTypes,
			Set<String> nonColumnProperties) {
		public Context {
			propertyTypes = Map.copyOf(propertyTypes);
			nonColumnProperties = Set.copyOf(nonColumnProperties);
		}
	}

	/** Closeable per-run validation session; not thread-safe. */
	interface Session extends AutoCloseable {

		/**
		 * Returns true when this mapped property has constraints to evaluate. Checked
		 * once per column (or per JSONL/YAML column plan) so unconstrained properties
		 * incur zero per-row overhead.
		 */
		boolean appliesTo(String propertyName);

		/**
		 * Validates one cell value (already converted to the property's Java type, or
		 * {@code null}) and emits each violation message to {@code violations} in
		 * deterministic order.
		 */
		void validate(String propertyName, Object value, Consumer<String> violations);

		@Override
		void close();
	}
}
