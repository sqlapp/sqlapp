/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Java 25 source names and literals, independent of the JVM locale. */
final class EntityGenerationNames {
	// Java 25 reserved keywords and literals. Contextual words are checked
	// separately for type names.
	private static final Set<String> RESERVED = Set.of("abstract", "assert", "boolean", "break", "byte", "case",
			"catch", "char", "class", "const", "continue", "default", "do", "double", "else", "enum", "extends",
			"final", "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int", "interface",
			"long", "native", "new", "package", "private", "protected", "public", "return", "short", "static",
			"strictfp", "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void",
			"volatile", "while", "_", "true", "false", "null");
	private static final Set<String> RESTRICTED_TYPES = Set.of("var", "yield", "record", "sealed", "permits");

	private EntityGenerationNames() {
	}

	static boolean identifier(final String name) {
		return name != null && !name.isEmpty() && !RESERVED.contains(name)
				&& Character.isJavaIdentifierStart(name.codePointAt(0))
				&& name.codePoints().allMatch(Character::isJavaIdentifierPart)
				&& name.codePoints().noneMatch(Character::isIdentifierIgnorable);
	}

	static boolean typeIdentifier(final String name) {
		return identifier(name) && !RESTRICTED_TYPES.contains(name);
	}

	static boolean packageName(final String name) {
		if (name == null || name.isEmpty())
			return false;
		for (final String segment : name.split("\\.", -1))
			if (!identifier(segment))
				return false;
		return true;
	}

	static String camel(final String input, final boolean property) {
		if (input == null)
			return "";
		final List<String> words = new ArrayList<>();
		final StringBuilder word = new StringBuilder();
		input.codePoints().forEach(cp -> {
			if (cp == '_' || !Character.isJavaIdentifierPart(cp)) {
				if (!word.isEmpty()) {
					words.add(word.toString());
					word.setLength(0);
				}
			} else
				word.appendCodePoint(cp);
		});
		if (!word.isEmpty())
			words.add(word.toString());
		final boolean upper = input.codePoints().noneMatch(Character::isLowerCase);
		final StringBuilder result = new StringBuilder();
		for (int i = 0; i < words.size(); i++) {
			String value = upper ? words.get(i).toLowerCase(Locale.ROOT) : words.get(i);
			if (i == 0 && property) {
				int end = 0;
				while (end < value.length() && Character.isUpperCase(value.codePointAt(end)))
					end += Character.charCount(value.codePointAt(end));
				if (end > 0) {
					if (end < value.length() && Character.isLowerCase(value.codePointAt(end))
							&& end > Character.charCount(value.codePointAt(0)))
						end = value.offsetByCodePoints(end, -1);
					value = value.substring(0, end).toLowerCase(Locale.ROOT) + value.substring(end);
				} else
					value = first(value, false);
			} else
				value = first(value, true);
			result.append(value);
		}
		if (!result.isEmpty() && Character.isDigit(result.codePointAt(0)))
			result.insert(0, '_');
		return result.toString();
	}

	static String first(final String text, final boolean upper) {
		if (text.isEmpty())
			return text;
		final int cp = text.codePointAt(0);
		return new String(Character.toChars(upper ? Character.toUpperCase(cp) : Character.toLowerCase(cp)))
				+ text.substring(Character.charCount(cp));
	}

	static String portable(final String path) {
		return Normalizer.normalize(Normalizer.normalize(path, Normalizer.Form.NFC).toLowerCase(Locale.ROOT),
				Normalizer.Form.NFC);
	}

	static String literal(final String value) {
		final StringBuilder b = new StringBuilder("\"");
		for (int i = 0; i < value.length(); i++) {
			final char c = value.charAt(i);
			switch (c) {
			case '"' -> b.append("\\\"");
			case '\\' -> b.append("\\\\");
			case '\n' -> b.append("\\n");
			case '\r' -> b.append("\\r");
			case '\t' -> b.append("\\t");
			case '\b' -> b.append("\\b");
			case '\f' -> b.append("\\f");
			default -> {
				if (c < 32 || c == 127)
					b.append(String.format(Locale.ROOT, "\\%03o", (int) c));
				else if (Character.isSurrogate(c)
						&& !(Character.isHighSurrogate(c) && i + 1 < value.length()
								&& Character.isLowSurrogate(value.charAt(i + 1)))
						&& !(Character.isLowSurrogate(c) && i > 0 && Character.isHighSurrogate(value.charAt(i - 1))))
					b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
				else
					b.append(c);
			}
			}
		}
		return b.append('"').toString();
	}
}
