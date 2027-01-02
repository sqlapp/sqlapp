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

package dev.sqlapp.data.db.command.generator.testdata;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import dev.sqlapp.data.schemas.Column;

/**
 * Supplies realistic test data, such as names and addresses, for one locale.
 * Implementations are found with {@link java.util.ServiceLoader}, so a JAR on
 * the class path adds a language, a region or organization-specific data.
 */
public interface TestDataProvider {
	/**
	 * The language and region of the data.
	 *
	 * @return locale, or {@link Locale#ROOT} for data that suits every locale
	 */
	Locale getLocale();

	/**
	 * Names that a column can use as its {@code generator}, such as
	 * {@code person.fullName}. A name must not contain {@code @}.
	 *
	 * @return generator names
	 */
	Set<String> getGeneratorNames();

	/**
	 * Creates the values of one row.
	 *
	 * @param context identity of the row and source of its random values
	 * @return row
	 */
	TestDataRow createRow(TestDataContext context);

	/**
	 * Generator names that {@link #filter(TestDataFilter)} supports.
	 *
	 * @return subset of {@link #getGeneratorNames()}; empty when the data cannot be
	 *         filtered
	 */
	default Set<String> getFilterNames() {
		return Set.of();
	}

	/**
	 * Creates a provider that chooses only from matching data.
	 *
	 * @param filter conditions; all names are in {@link #getFilterNames()}
	 * @return restricted provider
	 * @throws IllegalArgumentException if no data matches
	 */
	default TestDataProvider filter(final TestDataFilter filter) {
		return this;
	}

	/**
	 * Suggests a generator for a column when configuration templates are created.
	 *
	 * @param column column of the Schema model
	 * @return one of {@link #getGeneratorNames()}, or empty when the column does not
	 *         clearly match one
	 */
	default Optional<String> inferGenerator(final Column column) {
		return Optional.empty();
	}
}
