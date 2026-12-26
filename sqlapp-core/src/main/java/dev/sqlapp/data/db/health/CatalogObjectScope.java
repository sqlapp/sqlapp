/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.health;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import dev.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * Selects catalog objects by the settings {@code schemas} and
 * {@code excludeObjects}, and remembers which entries matched something. Names
 * are compared exactly, including case; {@code *} stands for any text.
 */
public final class CatalogObjectScope {
	private final Map<String, Pattern> schemas;
	private final Map<String, Pattern> excludes;
	private final Set<Pattern> used = new HashSet<>();

	/**
	 * @param schemas        schema names or patterns; empty for every schema
	 * @param excludeObjects names or patterns of {@code schema.object} or
	 *                       {@code schema.table.object}
	 */
	public CatalogObjectScope(final List<String> schemas, final List<String> excludeObjects) {
		this.schemas = patterns(schemas);
		this.excludes = patterns(excludeObjects);
	}

	/**
	 * Whether an object that belongs to no schema, such as a database, is not
	 * excluded. {@code schemas} does not apply to it.
	 */
	public boolean includesWithoutSchema(final DiagnosticTarget target) {
		return !matches(excludes, target.name());
	}

	/** Whether the object is in a selected schema and not excluded. */
	public boolean includes(final DiagnosticTarget target) {
		final String schema = target.schema() == null ? "" : target.schema();
		if (!schemas.isEmpty() && !matches(schemas, schema)) {
			return false;
		}
		final String prefix = target.schema() == null ? "" : schema + ".";
		final String owner = prefix + (target.parent() == null ? target.name() : target.parent());
		final String full = target.parent() == null ? owner : owner + "." + target.name();
		return !matches(excludes, owner, full);
	}

	/** Entries of {@code schemas} that matched nothing. */
	public List<String> unmatchedSchemas() {
		return unmatched(schemas);
	}

	/** Entries of {@code excludeObjects} that matched nothing. */
	public List<String> unmatchedExcludes() {
		return unmatched(excludes);
	}

	/** Every entry that matched nothing. */
	public List<String> unmatched() {
		return java.util.stream.Stream.concat(unmatchedSchemas().stream(), unmatchedExcludes().stream()).toList();
	}

	private List<String> unmatched(final Map<String, Pattern> patterns) {
		return patterns.entrySet().stream().filter(entry -> !used.contains(entry.getValue())).map(Map.Entry::getKey)
				.toList();
	}

	/** Every entry is tried, so that each one that matches counts as used. */
	private boolean matches(final Map<String, Pattern> patterns, final String... texts) {
		boolean matched = false;
		for (final Pattern pattern : patterns.values()) {
			for (final String text : texts) {
				if (pattern.matcher(text).matches()) {
					used.add(pattern);
					matched = true;
				}
			}
		}
		return matched;
	}

	/** Patterns with {@code *} for any text; every other character is literal. */
	private static Map<String, Pattern> patterns(final List<String> texts) {
		final Map<String, Pattern> patterns = new LinkedHashMap<>();
		for (final String text : texts) {
			final StringBuilder regex = new StringBuilder();
			for (final String part : text.split("\\*", -1)) {
				if (!regex.isEmpty()) {
					regex.append(".*");
				}
				regex.append(Pattern.quote(part));
			}
			patterns.put(text, Pattern.compile(regex.toString(), Pattern.DOTALL));
		}
		return patterns;
	}
}
