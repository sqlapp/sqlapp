/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.sql.node;

import java.util.Set;

import dev.sqlapp.data.parameter.ParameterDefinition;

/**
 * Extracts statically determinable root parameter names from MVEL expressions,
 * excluding loop-local variables, method/function names, and {@code new} type
 * names, and reporting {@link ParameterDefinition#unknown()} when an expression
 * uses constructs whose parameters cannot be determined statically.
 */
final class ExpressionParameterExtractor {

	private static final Set<String> MVEL_RESERVED = Set.of("true", "false", "null", "new", "in", "is",
			"instanceof", "isEmpty", "isNotEmpty", "empty", "nil", "and", "or", "not");

	private static final Set<String> DYNAMIC_KEYWORDS = Set.of("this", "var", "def", "import", "foreach",
			"for", "while", "do", "return", "with");

	private ExpressionParameterExtractor() {
	}

	static void extract(final String expr, final Set<String> loopLocals, final Set<ParameterDefinition> out) {
		if (expr == null || expr.isEmpty()) {
			return;
		}
		final int len = expr.length();
		int i = 0;
		char quote = 0;
		while (i < len) {
			final char c = expr.charAt(i);
			if (quote != 0) {
				if (c == '\\' && i + 1 < len) {
					i += 2;
					continue;
				}
				if (c == quote) {
					quote = 0;
				}
				i++;
				continue;
			}
			if (c == '\'' || c == '"') {
				quote = c;
				i++;
				continue;
			}
			// Multi-statement MVEL script or block cannot be analyzed statically.
			if (c == ';') {
				out.add(ParameterDefinition.unknown());
				i++;
				continue;
			}
			// MVEL projection/selection syntax: ($ in ...)
			if (c == '$' && (i + 1 == len || !isIdentPart(expr.charAt(i + 1)))) {
				out.add(ParameterDefinition.unknown());
				i++;
				continue;
			}
			if (isIdentStart(c)) {
				final int start = i;
				i++;
				while (i < len && isIdentPart(expr.charAt(i))) {
					i++;
				}
				final String name = expr.substring(start, i);

				// Skip property/method names after '.'
				int prev = start - 1;
				while (prev >= 0 && isWhitespace(expr.charAt(prev))) {
					prev--;
				}
				if (prev >= 0 && expr.charAt(prev) == '.') {
					continue;
				}

				// Handle 'new <qualified.TypeName>[<generics>](...)'
				if ("new".equals(name)) {
					i = skipTypeNameAfterNew(expr, i, len, out);
					continue;
				}

				if (DYNAMIC_KEYWORDS.contains(name)) {
					out.add(ParameterDefinition.unknown());
					continue;
				}

				int next = skipWhitespace(expr, i, len);

				// Skip direct function calls such as isEmpty(x), range(3), but mark eval(...) unknown.
				if (next < len && expr.charAt(next) == '(') {
					if ("eval".equals(name)) {
						out.add(ParameterDefinition.unknown());
					}
					continue;
				}

				if (MVEL_RESERVED.contains(name)) {
					continue;
				}

				// Detect fully-qualified static class reference like java.lang.System.currentTimeMillis()
				// (lowercase package prefix followed by .UpperCaseType)
				if (next < len && expr.charAt(next) == '.' && !loopLocals.contains(name)
						&& isQualifiedStaticClassChain(expr, start, len)) {
					// Outside the JDK packages this can also be a property such as row.Address.city.
					if (!"java".equals(name) && !"javax".equals(name)) {
						out.add(ParameterDefinition.unknown());
					}
					i = skipQualifiedName(expr, start, len);
					continue;
				}

				if (!loopLocals.contains(name)) {
					out.add(new ParameterDefinition(name));
				}
				continue;
			}
			i++;
		}
		if (quote != 0) {
			out.add(ParameterDefinition.unknown());
		}
	}

	/**
	 * Advances past a type name immediately following {@code new}, e.g.
	 * {@code java.util.Date}, {@code java.util.ArrayList<String>}, {@code int}.
	 * Constructor arguments in {@code (...)} or array sizes in {@code [...]} are
	 * left for the main loop to scan.
	 */
	private static int skipTypeNameAfterNew(final String expr, int pos, final int len,
			final Set<ParameterDefinition> out) {
		pos = skipWhitespace(expr, pos, len);
		if (pos >= len || !isIdentStart(expr.charAt(pos))) {
			out.add(ParameterDefinition.unknown());
			return pos;
		}
		pos = skipQualifiedName(expr, pos, len);
		// Skip optional generic type arguments <...>
		int next = skipWhitespace(expr, pos, len);
		if (next < len && expr.charAt(next) == '<') {
			int depth = 1;
			next++;
			while (next < len && depth > 0) {
				final char ch = expr.charAt(next);
				if (ch == '<') {
					depth++;
				} else if (ch == '>') {
					depth--;
				}
				next++;
			}
			pos = next;
		}
		return pos;
	}

	/**
	 * Returns {@code true} when the dotted chain starting at {@code start} looks
	 * like a fully-qualified Java class reference (one or more lowercase package
	 * segments followed by a segment starting with an uppercase letter, e.g.
	 * {@code java.lang.System.currentTimeMillis()} or {@code java.time.LocalDate.now()}).
	 */
	private static boolean isQualifiedStaticClassChain(final String expr, final int start, final int len) {
		if (!Character.isLowerCase(expr.charAt(start))) {
			return false;
		}
		int p = start;
		int segments = 0;
		while (p < len) {
			final int segStart = p;
			if (!isIdentStart(expr.charAt(p))) {
				return false;
			}
			p++;
			while (p < len && isIdentPart(expr.charAt(p))) {
				p++;
			}
			segments++;
			if (segments >= 2 && Character.isUpperCase(expr.charAt(segStart))) {
				// Ensure it is not a bean property like a.B followed by nothing, unless followed by '.' or '('
				final int after = skipWhitespace(expr, p, len);
				if (after < len && (expr.charAt(after) == '.' || expr.charAt(after) == '(')) {
					return true;
				}
			}
			p = skipWhitespace(expr, p, len);
			if (p < len && expr.charAt(p) == '.') {
				p = skipWhitespace(expr, p + 1, len);
			} else {
				break;
			}
		}
		return false;
	}

	private static int skipQualifiedName(final String expr, int pos, final int len) {
		while (pos < len && isIdentPart(expr.charAt(pos))) {
			pos++;
		}
		while (true) {
			final int dot = skipWhitespace(expr, pos, len);
			if (dot >= len || expr.charAt(dot) != '.') {
				return pos;
			}
			final int nextStart = skipWhitespace(expr, dot + 1, len);
			if (nextStart >= len || !isIdentStart(expr.charAt(nextStart))) {
				return pos;
			}
			pos = nextStart;
			while (pos < len && isIdentPart(expr.charAt(pos))) {
				pos++;
			}
		}
	}

	private static int skipWhitespace(final String expr, int pos, final int len) {
		while (pos < len && isWhitespace(expr.charAt(pos))) {
			pos++;
		}
		return pos;
	}

	private static boolean isWhitespace(final char c) {
		return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == '\u000B';
	}

	private static boolean isIdentStart(final char c) {
		return Character.isJavaIdentifierStart(c);
	}

	private static boolean isIdentPart(final char c) {
		return Character.isJavaIdentifierPart(c);
	}
}
