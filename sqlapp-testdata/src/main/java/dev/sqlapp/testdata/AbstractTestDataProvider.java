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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import dev.sqlapp.data.db.command.generator.testdata.TestDataContext;
import dev.sqlapp.data.db.command.generator.testdata.TestDataFilter;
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

	private static final Map<String, Function<AbstractRow.Card, String>> CARD_FIELDS = Map.of("payment.cardBrand",
			AbstractRow.Card::brand);

	private final Locale locale;
	/** Null when the data is not restricted. */
	protected final TestDataFilter filter;
	protected final AbstractRow.Common common;
	private static final String AGE = "person.age";
	private static final Pattern AGE_RANGE = Pattern.compile("(\\d{1,3})(?:\\s*-\\s*(\\d{1,3}))?");
	private static final int MAX_AGE = 120;
	/** Ages of adults, used without a filter. */
	private static final List<Integer> DEFAULT_AGES = IntStream.rangeClosed(18, 79).boxed().toList();
	private final Map<String, Definition<R>> definitions = new LinkedHashMap<>();

	protected AbstractTestDataProvider(final Locale locale, final TestDataFilter filter) {
		this.locale = locale;
		this.filter = filter;
		this.common = new AbstractRow.Common(
				filter == null ? AbstractRow.TEST_CARDS : filter.apply(AbstractRow.TEST_CARDS, CARD_FIELDS),
				ages(filter));
		define(AGE, AbstractRow::age, 3);
		define("person.birthDate", AbstractRow::birthDate, 10);
		defineUnique("internet.email", AbstractRow::email, 42);
		defineUnique("internet.userName", AbstractRow::userName, 30);
		define("internet.url", AbstractRow::url, 32);
		define("internet.ipAddress", AbstractRow::ipAddress, 14);
		define("payment.cardBrand", AbstractRow::cardBrand, 10);
		define("payment.cardNumber", AbstractRow::cardNumber, 16);
		define("payment.maskedCardNumber", AbstractRow::maskedCardNumber, 16);
		define("payment.cardLast4", AbstractRow::cardLast4, 4);
		define("payment.cardHolder", AbstractRow::cardHolder, 25);
		define("payment.cardExpiry", AbstractRow::cardExpiry, 5);
		defineUnique("payment.syntheticCardNumber", AbstractRow::syntheticCardNumber, 16);
	}

	/** Ages are numbers, so a filter names single ages or ranges such as 20-39. */
	private static List<Integer> ages(final TestDataFilter filter) {
		if (filter == null || !filter.getConditions().containsKey(AGE)) {
			return DEFAULT_AGES;
		}
		return filter.getConditions().get(AGE).stream().flatMap(value -> {
			final Matcher matcher = AGE_RANGE.matcher(value);
			if (matcher.matches()) {
				final int from = Integer.parseInt(matcher.group(1));
				final int to = matcher.group(2) == null ? from : Integer.parseInt(matcher.group(2));
				if (from <= to && to <= MAX_AGE) {
					return IntStream.rangeClosed(from, to).boxed();
				}
			}
			throw new IllegalArgumentException("filter " + AGE + ": invalid value " + value
					+ ". Use an age such as 30 or a range such as 20-39, up to " + MAX_AGE + ".");
		}).distinct().toList();
	}

	protected final void define(final String name, final Function<R, Object> value, final int maxLength) {
		definitions.put(name, new Definition<>(value, maxLength, false));
	}

	private void defineUnique(final String name, final Function<R, Object> value, final int maxLength) {
		definitions.put(name, new Definition<>(value, maxLength, true));
	}

	protected abstract R newRow(TestDataContext context);

	/** Fields of the locale data that a filter can use. */
	protected abstract Set<String> getLocaleFilterNames();

	@Override
	public Set<String> getFilterNames() {
		final Set<String> names = new TreeSet<>(getLocaleFilterNames());
		names.addAll(CARD_FIELDS.keySet());
		names.add(AGE);
		return names;
	}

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
		return ColumnNameRules.infer(column, definitions, locale);
	}
}
