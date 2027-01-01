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

import java.util.HashMap;
import java.util.IllformedLocaleException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.TreeSet;
import java.util.stream.Collectors;

import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.util.CommonUtils;

/**
 * The {@link TestDataProvider}s that apply to one locale.
 */
public final class TestDataProviders {
	private final Locale locale;
	private final List<TestDataProvider> providers;
	/** Conditions by group; the empty group applies to all groups. */
	private final Map<String, Map<String, List<String>>> filters;
	private final Map<Key, TestDataProvider> filtered = new HashMap<>();

	private record Key(TestDataProvider provider, String group) {
	}

	private TestDataProviders(final Locale locale, final List<TestDataProvider> providers,
			final Map<String, Map<String, List<String>>> filters) {
		this.locale = locale;
		this.providers = providers;
		this.filters = filters;
	}

	/**
	 * Selects the providers on the class path for a locale.
	 *
	 * @param languageTag language tag such as {@code ja-JP}, or a language alone when
	 *                    only one region is available. Blank uses the JVM default
	 *                    locale when there is data for its language.
	 * @return providers; never empty
	 */
	public static TestDataProviders resolve(final String languageTag) {
		return resolve(languageTag, load());
	}

	static TestDataProviders resolve(final String languageTag, final List<TestDataProvider> all) {
		if (all.isEmpty()) {
			throw new IllegalArgumentException("No test data provider was found."
					+ " Add sqlapp-testdata to the runtime class path to use generator.");
		}
		final boolean explicit = !CommonUtils.isBlank(languageTag);
		final Locale requested = explicit ? parse(languageTag) : Locale.getDefault();
		final Optional<Locale> match = match(requested, explicit, all);
		if (match.isEmpty() && (explicit || all.stream().noneMatch(TestDataProviders::isCommon))) {
			throw new IllegalArgumentException("No test data for locale " + requested.toLanguageTag()
					+ (explicit ? "" : " (the JVM default)") + ". Available locales: " + locales(all)
					+ ". Set locale in the configuration or dataLocale on the command or task.");
		}
		return create(match.orElse(Locale.ROOT), all);
	}

	/**
	 * Selects providers for optional use, such as suggestions in templates.
	 *
	 * @param languageTag explicit language tag, or blank for the JVM default locale
	 * @return providers, or empty when no locale was requested and there is no data
	 *         for the JVM default locale
	 */
	public static Optional<TestDataProviders> find(final String languageTag) {
		final List<TestDataProvider> all = load();
		if (CommonUtils.isBlank(languageTag)) {
			final Optional<Locale> match = match(Locale.getDefault(), false, all);
			if (match.isEmpty() && all.stream().noneMatch(TestDataProviders::isCommon)) {
				return Optional.empty();
			}
			return Optional.of(create(match.orElse(Locale.ROOT), all));
		}
		return Optional.of(resolve(languageTag, all));
	}

	private static List<TestDataProvider> load() {
		return ServiceLoader.load(TestDataProvider.class).stream().map(ServiceLoader.Provider::get).toList();
	}

	private static TestDataProviders create(final Locale locale, final List<TestDataProvider> all) {
		return new TestDataProviders(locale,
				all.stream().filter(p -> isCommon(p) || p.getLocale().equals(locale)).toList(), Map.of());
	}

	private static boolean isCommon(final TestDataProvider provider) {
		return Locale.ROOT.equals(provider.getLocale());
	}

	private static Optional<Locale> match(final Locale requested, final boolean explicit,
			final List<TestDataProvider> all) {
		final List<Locale> available = all.stream().filter(p -> !isCommon(p)).map(TestDataProvider::getLocale)
				.distinct().toList();
		if (available.contains(requested)) {
			return Optional.of(requested);
		}
		// "en" selects en-US, but an explicit en-GB must not silently produce US data.
		if (explicit && !requested.getCountry().isEmpty()) {
			return Optional.empty();
		}
		final List<Locale> sameLanguage = available.stream()
				.filter(l -> l.getLanguage().equals(requested.getLanguage())).toList();
		return sameLanguage.size() == 1 ? Optional.of(sameLanguage.get(0)) : Optional.empty();
	}

	private static Locale parse(final String languageTag) {
		try {
			return new Locale.Builder().setLanguageTag(languageTag.trim().replace('_', '-')).build();
		} catch (IllformedLocaleException e) {
			throw new IllegalArgumentException(
					"Invalid test data locale: " + languageTag + ". Use a language tag such as ja-JP.", e);
		}
	}

	private static String locales(final List<TestDataProvider> all) {
		return all.stream().filter(p -> !isCommon(p)).map(p -> p.getLocale().toLanguageTag()).distinct().sorted()
				.collect(Collectors.joining(", "));
	}

	/**
	 * @return locale of the selected data, or {@link Locale#ROOT} when only data for
	 *         every locale applies
	 */
	public Locale getLocale() {
		return locale;
	}

	/**
	 * Suggests a generator for a column.
	 *
	 * @param column column
	 * @return generator name, or empty
	 */
	public Optional<String> inferGenerator(final Column column) {
		return providers.stream().map(p -> p.inferGenerator(column)).flatMap(Optional::stream).findFirst();
	}

	/**
	 * Restricts the data.
	 *
	 * @param filter accepted values by generator name, see {@link TestDataFilter}.
	 *               {@code name@group} applies to this group only and replaces the
	 *               condition of {@code name} there. Null or empty does not restrict.
	 * @return providers with the filter
	 */
	public TestDataProviders withFilter(final Map<String, List<String>> filter) {
		final Map<String, Map<String, List<String>>> map = new LinkedHashMap<>();
		if (filter != null) {
			filter.forEach((key, values) -> {
				final String[] parts = split("filter", key);
				if (providers.stream().noneMatch(p -> p.getFilterNames().contains(parts[0]))) {
					final TreeSet<String> names = new TreeSet<>();
					providers.forEach(p -> names.addAll(p.getFilterNames()));
					throw new IllegalArgumentException("Cannot filter by " + parts[0] + " for locale "
							+ locale.toLanguageTag() + ". Available names: " + String.join(", ", names));
				}
				map.computeIfAbsent(parts[1], k -> new LinkedHashMap<>()).put(parts[0], values);
			});
		}
		return new TestDataProviders(locale, providers, map);
	}

	private TestDataProvider filter(final TestDataProvider provider, final String group) {
		return filtered.computeIfAbsent(new Key(provider, group), key -> {
			final Map<String, List<String>> conditions = new LinkedHashMap<>(filters.getOrDefault("", Map.of()));
			conditions.putAll(filters.getOrDefault(group, Map.of()));
			conditions.keySet().retainAll(provider.getFilterNames());
			return conditions.isEmpty() ? provider : provider.filter(new TestDataFilter(conditions));
		});
	}

	/** Splits {@code name@group}; the group is empty when there is none. */
	private static String[] split(final String setting, final String value) {
		final String text = value.trim();
		final int at = text.indexOf('@');
		final String group = at < 0 ? "" : text.substring(at + 1);
		if (at >= 0 && group.isBlank()) {
			throw new IllegalArgumentException(setting + " has an empty group after @: " + value);
		}
		return new String[] { at < 0 ? text : text.substring(0, at), group };
	}

	/**
	 * Resolves the {@code generator} setting of a column.
	 *
	 * @param generator {@code name} or {@code name@group}. Columns of one row with
	 *                  the same group, or without a group, get related values.
	 * @return resolved generator
	 */
	public Generator getGenerator(final String generator) {
		final String[] parts = split("generator", generator);
		final String name = parts[0];
		final String group = parts[1];
		final List<TestDataProvider> matches = providers.stream().filter(p -> p.getGeneratorNames().contains(name))
				.toList();
		if (matches.isEmpty()) {
			final TreeSet<String> names = new TreeSet<>();
			providers.forEach(p -> names.addAll(p.getGeneratorNames()));
			throw new IllegalArgumentException("Unknown generator " + name + " for locale " + locale.toLanguageTag()
					+ ". Available generators: " + String.join(", ", names));
		}
		if (matches.size() > 1) {
			throw new IllegalArgumentException("Several providers supply generator " + name + ": "
					+ matches.stream().map(p -> p.getClass().getName()).collect(Collectors.joining(", ")));
		}
		return new Generator(filter(matches.get(0), group), name, group);
	}

	/**
	 * A generator of a column.
	 *
	 * @param provider provider that supplies the values
	 * @param name     generator name
	 * @param group    group of related values; empty for the default group
	 */
	public record Generator(TestDataProvider provider, String name, String group) {
	}

	/**
	 * The values of one table row, created on first use.
	 */
	public static final class Row {
		private final TestDataContext context;
		private final Map<Key, TestDataRow> rows = new HashMap<>();

		public Row(final TestDataContext context) {
			this.context = context;
		}

		public Object get(final Generator generator) {
			return rows.computeIfAbsent(new Key(generator.provider(), generator.group()),
					key -> key.provider().createRow(context.group(key.group()))).get(generator.name());
		}
	}
}
