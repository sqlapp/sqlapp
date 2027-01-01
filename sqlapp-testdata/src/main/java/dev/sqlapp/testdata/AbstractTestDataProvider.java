/**
 * Copyright (C) 2027-2027 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-testdata.
 *
 * sqlapp-testdata is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-testdata is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-testdata.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.testdata;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import dev.sqlapp.data.db.command.generator.testdata.TestDataContext;
import dev.sqlapp.data.db.command.generator.testdata.TestDataProvider;
import dev.sqlapp.data.db.command.generator.testdata.TestDataRow;
import dev.sqlapp.data.schemas.Column;

/**
 * Base of the bundled providers: a table of generator names with their values.
 *
 * @param <R> row type
 */
abstract class AbstractTestDataProvider<R extends AbstractRow> implements TestDataProvider {
	/**
	 * @param value     reads the value from a row
	 * @param maxLength longest value, used to skip columns that are too short
	 * @param unique    whether the values are unique within a run
	 */
	record Definition<R>(Function<R, Object> value, int maxLength, boolean unique) {
	}

	private final Locale locale;
	private final Map<String, Definition<R>> definitions = new LinkedHashMap<>();

	protected AbstractTestDataProvider(final Locale locale) {
		this.locale = locale;
		defineUnique("internet.email", AbstractRow::email, 42);
		defineUnique("internet.userName", AbstractRow::userName, 30);
		define("payment.cardBrand", AbstractRow::cardBrand, 10);
		define("payment.cardNumber", AbstractRow::cardNumber, 16);
		defineUnique("payment.syntheticCardNumber", AbstractRow::syntheticCardNumber, 16);
	}

	protected final void define(final String name, final Function<R, Object> value, final int maxLength) {
		definitions.put(name, new Definition<>(value, maxLength, false));
	}

	private void defineUnique(final String name, final Function<R, Object> value, final int maxLength) {
		definitions.put(name, new Definition<>(value, maxLength, true));
	}

	protected abstract R newRow(TestDataContext context);

	Map<String, Definition<R>> getDefinitions() {
		return definitions;
	}

	@Override
	public Locale getLocale() {
		return locale;
	}

	@Override
	public Set<String> getGeneratorNames() {
		return Collections.unmodifiableSet(definitions.keySet());
	}

	@Override
	public TestDataRow createRow(final TestDataContext context) {
		final R row = newRow(context);
		return name -> {
			final Definition<R> definition = definitions.get(name);
			if (definition == null) {
				throw new IllegalArgumentException("Unknown generator: " + name);
			}
			return definition.value().apply(row);
		};
	}

	@Override
	public Optional<String> inferGenerator(final Column column) {
		return ColumnNameRules.infer(column, definitions);
	}
}
