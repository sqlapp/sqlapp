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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import dev.sqlapp.util.CommonUtils;

/**
 * Restricts the data that a {@link TestDataProvider} chooses from, for example
 * to the addresses of one region. The keys are generator names such as
 * {@code address.region}. An entry must match one value of every key. A value
 * can contain {@code *} for any text.
 */
public final class TestDataFilter {
	private static final int MAX_LISTED = 60;
	private static final int MAX_SUGGESTED = 5;

	private final Map<String, List<String>> conditions;

	/**
	 * @param conditions accepted values by generator name
	 */
	public TestDataFilter(final Map<String, ? extends Collection<String>> conditions) {
		final Map<String, List<String>> map = new LinkedHashMap<>();
		conditions.forEach((name, values) -> {
			final List<String> list = values == null ? List.of()
					: values.stream().filter(v -> !CommonUtils.isBlank(v)).map(String::trim).toList();
			if (list.isEmpty()) {
				throw new IllegalArgumentException("filter " + name + " has no value.");
			}
			map.put(name.trim(), list);
		});
		this.conditions = Collections.unmodifiableMap(map);
	}

	/**
	 * @return accepted values by generator name
	 */
	public Map<String, List<String>> getConditions() {
		return conditions;
	}

	/**
	 * Selects the entries that match. Conditions on names that are not in
	 * {@code fields} are left to other lists of the provider.
	 *
	 * @param entries entries to choose from
	 * @param fields  reads the value of a generator name from an entry
	 * @return matching entries; never empty
	 * @throws IllegalArgumentException if a value or the combination matches nothing
	 */
	public <T> List<T> apply(final List<T> entries, final Map<String, Function<T, String>> fields) {
		List<T> result = entries;
		final List<String> applied = new ArrayList<>();
		for (final Map.Entry<String, List<String>> condition : conditions.entrySet()) {
			final Function<T, String> field = fields.get(condition.getKey());
			if (field == null) {
				continue;
			}
			final Set<String> available = entries.stream().map(field)
					.collect(Collectors.toCollection(LinkedHashSet::new));
			final Set<String> accepted = new LinkedHashSet<>();
			for (final String value : condition.getValue()) {
				final List<String> matches = match(value, available);
				if (matches.isEmpty()) {
					throw new IllegalArgumentException(
							"filter " + condition.getKey() + ": no data for " + value + "." + hint(value, available));
				}
				accepted.addAll(matches);
			}
			result = result.stream().filter(e -> accepted.contains(field.apply(e))).toList();
			applied.add(condition.getKey() + "=" + String.join(",", condition.getValue()));
		}
		if (result.isEmpty()) {
			throw new IllegalArgumentException("No data matches the whole filter " + String.join("; ", applied) + ".");
		}
		return result;
	}

	private static List<String> match(final String value, final Set<String> available) {
		if (value.indexOf('*') < 0) {
			return available.contains(value) ? List.of(value) : List.of();
		}
		final Pattern pattern = Pattern
				.compile(Pattern.compile("\\*").splitAsStream(value).map(Pattern::quote).collect(Collectors.joining(".*"))
						+ (value.endsWith("*") ? ".*" : ""), Pattern.DOTALL);
		return available.stream().filter(v -> pattern.matcher(v).matches()).toList();
	}

	private static String hint(final String value, final Set<String> available) {
		final String text = value.replace("*", "");
		final List<String> similar = available.stream().filter(v -> !text.isEmpty() && (v.contains(text) || text.contains(v)))
				.limit(MAX_SUGGESTED).toList();
		if (!similar.isEmpty()) {
			return " Similar values: " + String.join(", ", similar) + ". Use * for a partial match, such as " + text + "*.";
		}
		return available.size() > MAX_LISTED ? "" : " Available values: " + String.join(", ", available);
	}

	/**
	 * Reads the one-line form that Excel templates use, such as
	 * {@code address.region=東京都,神奈川県; person.gender=FEMALE}.
	 *
	 * @param text text; semicolons or line breaks separate the keys
	 * @return accepted values by generator name, or null for a blank text
	 */
	public static Map<String, List<String>> parse(final String text) {
		if (CommonUtils.isBlank(text)) {
			return null;
		}
		final Map<String, List<String>> result = new LinkedHashMap<>();
		for (final String part : text.split("[;\\r\\n]+")) {
			if (part.isBlank()) {
				continue;
			}
			final int at = part.indexOf('=');
			if (at <= 0) {
				throw new IllegalArgumentException(
						"Invalid filter: " + part.trim() + ". Use for example address.region=東京都,神奈川県");
			}
			final List<String> values = new ArrayList<>();
			for (final String value : part.substring(at + 1).split(",")) {
				if (!value.isBlank()) {
					values.add(value.trim());
				}
			}
			result.computeIfAbsent(part.substring(0, at).trim(), k -> new ArrayList<>()).addAll(values);
		}
		return result;
	}

	/**
	 * Writes the form that {@link #parse(String)} reads.
	 *
	 * @param conditions accepted values by generator name, or null
	 * @return text, or null when there is no condition
	 */
	public static String format(final Map<String, List<String>> conditions) {
		if (CommonUtils.isEmpty(conditions)) {
			return null;
		}
		return conditions.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue().stream()
				// A comma would separate values; * matches it.
				.map(v -> v.replaceAll("[,;\\r\\n]", "*")).collect(Collectors.joining(",")))
				.collect(Collectors.joining("; "));
	}
}
