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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.junit.jupiter.api.Test;

import dev.sqlapp.data.db.command.generator.config.ColumnGeneratorConfig;
import dev.sqlapp.data.db.command.generator.config.TableGeneratorConfig;

class TestDataProvidersTest {

	private record Provider(Locale locale, String name) implements TestDataProvider {
		@Override
		public Locale getLocale() {
			return locale;
		}

		@Override
		public Set<String> getGeneratorNames() {
			return Set.of(name);
		}

		@Override
		public TestDataRow createRow(final TestDataContext context) {
			return n -> locale + ":" + n + ":" + context.rowSeed();
		}
	}

	private static String message(final org.junit.jupiter.api.function.Executable executable) {
		return assertThrows(IllegalArgumentException.class, executable).getMessage();
	}

	@Test
	void selectsTheLocaleAndCombinesCommonProviders() {
		final List<TestDataProvider> all = List.of(new Provider(Locale.JAPAN, "a"), new Provider(Locale.US, "a"),
				new Provider(Locale.ROOT, "employee.code"));
		assertEquals(Locale.JAPAN, TestDataProviders.resolve("ja", all).getLocale());
		assertEquals(Locale.JAPAN, TestDataProviders.resolve("ja_JP", all).getLocale());
		final TestDataProviders us = TestDataProviders.resolve("en-US", all);
		assertEquals(Locale.US, us.getGenerator("a").provider().getLocale());
		assertEquals(Locale.ROOT, us.getGenerator("employee.code").provider().getLocale());
		assertTrue(message(() -> TestDataProviders.resolve("en-GB", all)).contains("en-US, ja-JP"));
		assertTrue(message(() -> TestDataProviders.resolve("not a locale", all)).contains("ja-JP"));
	}

	@Test
	void aLanguageWithSeveralRegionsNeedsTheRegion() {
		final List<TestDataProvider> all = List.of(new Provider(Locale.UK, "a"), new Provider(Locale.US, "a"));
		assertTrue(message(() -> TestDataProviders.resolve("en", all)).contains("en-GB, en-US"));
	}

	@Test
	void rejectsNamesThatTwoProvidersSupply() {
		final TestDataProviders providers = TestDataProviders.resolve("ja-JP",
				List.of(new Provider(Locale.JAPAN, "a"), new Provider(Locale.ROOT, "a")));
		assertTrue(message(() -> providers.getGenerator("a")).contains("Several providers"));
		assertTrue(message(() -> providers.getGenerator("b")).contains("Available generators: a"));
		assertTrue(message(() -> providers.getGenerator("a@")).contains("empty group"));
	}

	@Test
	void aMissingProviderNamesTheJarOnlyWhenAGeneratorIsUsed() {
		final TableGeneratorConfig config = new TableGeneratorConfig();
		config.setName("T");
		final ColumnGeneratorConfig column = new ColumnGeneratorConfig();
		column.setName("NAME");
		config.addColumn(column);
		config.resolveGenerators(null, null);
		column.setGenerator("person.fullName");
		final String message = message(() -> config.resolveGenerators(null, null));
		assertTrue(message.contains("sqlapp-testdata") && message.contains("NAME"), message);
	}

	@Test
	void uniqueNumbersDoNotRepeatWithinTheBound() {
		final Set<Long> numbers = new HashSet<>();
		for (int i = 0; i < 1000; i++) {
			final long number = new TestDataContext(i, i, 5L, java.time.LocalDate.EPOCH).uniqueNumber("p", 1000);
			assertTrue(number >= 0 && number < 1000);
			numbers.add(number);
		}
		assertEquals(1000, numbers.size());
	}
}
