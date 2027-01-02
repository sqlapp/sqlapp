/* Copyright (C) 2027-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.swing;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

import javax.swing.text.JTextComponent;

/**
 * Fills path fields of a screen from the open project. A value that the user
 * changed stays until the fields are replaced for another project.
 */
final class ProjectDefaults {
	private static final class Value {
		final Supplier<Path> source;
		/** What was filled in last; null before the first project. */
		String provided;

		Value(final Supplier<Path> source) {
			this.source = source;
		}
	}

	private final Map<JTextComponent, Value> fields = new LinkedHashMap<>();

	/** @param source the path, or null when the project has none */
	void add(final JTextComponent field, final Supplier<Path> source) {
		fields.put(field, new Value(source));
	}

	/**
	 * Fills all fields. Without a value, a path of the project before is removed,
	 * while a path that was entered before the first project stays.
	 */
	void replace() {
		fields.forEach((field, value) -> {
			final String text = text(value);
			if (!text.isEmpty() || value.provided != null)
				set(field, text);
			value.provided = text;
		});
	}

	/** Fills the fields that the user did not change, for example new files. */
	void refresh() {
		fields.forEach((field, value) -> {
			if (value.provided == null || !field.getText().equals(value.provided))
				return;
			value.provided = text(value);
			set(field, value.provided);
		});
	}

	/** Leaves all values to the user, because the project was closed. */
	void release() {
		fields.values().forEach(value -> value.provided = null);
	}

	private static String text(final Value value) {
		final Path path = value.source.get();
		return path == null ? "" : path.toString();
	}

	private static void set(final JTextComponent field, final String text) {
		// An unchanged text must not invalidate a review.
		if (!field.getText().equals(text))
			field.setText(text);
	}
}
