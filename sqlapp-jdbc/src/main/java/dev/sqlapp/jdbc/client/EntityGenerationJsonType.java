/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/** Parses Java value types without accepting arbitrary source expressions. */
final class EntityGenerationJsonType {

	record Resolved(String source, Type type) {
	}

	private final String text;
	private final Function<String, Class<?>> resolver;
	private final Predicate<Class<?>> accessible;
	private int position;

	private EntityGenerationJsonType(final String text, final Function<String, Class<?>> resolver,
			final Predicate<Class<?>> accessible) {
		if (text == null || text.length() > 4096) {
			throw new IllegalArgumentException("Supply a JSON javaType of at most 4096 characters");
		}
		this.text = text;
		this.resolver = resolver;
		this.accessible = accessible;
	}

	static Resolved parse(final String text, final Function<String, Class<?>> resolver,
			final Predicate<Class<?>> accessible) {
		final var parser = new EntityGenerationJsonType(text, resolver, accessible);
		final Resolved result = parser.type(0);
		parser.space();
		if (parser.position != text.length()) {
			throw parser.invalid();
		}
		return result;
	}

	private Resolved type(final int depth) {
		if (depth > 64) {
			throw invalid();
		}
		space();
		final int start = position;
		while (position < text.length() && (Character.isJavaIdentifierPart(text.charAt(position))
				|| text.charAt(position) == '.')) {
			position++;
		}
		String name = text.substring(start, position);
		final Class<?> primitive = primitive(name);
		if (!name.contains(".") && primitive == null) {
			throw invalid();
		}
		final String[] segments = name.split("\\.", -1);
		for (int i = 0; primitive == null && i < segments.length; i++) {
			if (!(i == segments.length - 1 ? EntityGenerationNames.typeIdentifier(segments[i])
					: EntityGenerationNames.identifier(segments[i]))) {
				throw invalid();
			}
		}
		final List<Resolved> arguments = new ArrayList<>();
		if (take('<')) {
			do {
				arguments.add(type(depth + 1));
			} while (take(','));
			if (!take('>')) {
				throw invalid();
			}
		}
		if (!arguments.isEmpty() && !name.equals("java.util.Map") && !name.equals("java.util.List")) {
			throw new IllegalArgumentException("JSON generic syntax is limited to Map<String, T> and List<T>");
		}
		final Class<?> raw = primitive == null ? resolver.apply(name) : primitive;
		if (raw != null) {
			if (!accessible.test(raw) || raw.getCanonicalName() == null) {
				throw new IllegalArgumentException("JSON javaType must be accessible from the generated package: " + name);
			}
			name = raw.getCanonicalName();
			if (java.util.Collection.class.isAssignableFrom(raw) && raw != List.class
					|| java.util.Map.class.isAssignableFrom(raw) && raw != java.util.Map.class) {
				throw new IllegalArgumentException("Use Map<String, T> or List<T> interfaces for JSON collections");
			}
			if (raw.getTypeParameters().length != arguments.size()) {
				throw new IllegalArgumentException("Supply all type arguments for JSON javaType " + name);
			}
		}
		if (name.equals("java.util.Map") && (arguments.size() != 2
				|| !arguments.getFirst().source().equals("java.lang.String"))) {
			throw new IllegalArgumentException("Use java.util.Map<java.lang.String, T> for JSON values");
		}
		if (name.equals("java.util.List") && arguments.size() != 1) {
			throw new IllegalArgumentException("Use java.util.List<T> for JSON values");
		}
		Type resolved = raw;
		if (!arguments.isEmpty()) {
			name += "<" + String.join(", ", arguments.stream().map(Resolved::source).toList()) + ">";
			resolved = raw == null || arguments.stream().anyMatch(a -> a.type() == null) ? null
					: new Parameterized(raw, arguments.stream().map(Resolved::type).toArray(Type[]::new));
		}
		while (take('[')) {
			if (!take(']')) {
				throw invalid();
			}
			name += "[]";
			resolved = resolved == null ? null : resolved instanceof Class<?> c ? c.arrayType() : new Array(resolved);
		}
		if (resolved instanceof Class<?> c && c.isPrimitive()) {
			if (depth != 0) {
				throw new IllegalArgumentException("Use boxed Java types in JSON type arguments");
			}
			name = switch (name) {
			case "boolean" -> "java.lang.Boolean";
			case "byte" -> "java.lang.Byte";
			case "short" -> "java.lang.Short";
			case "int" -> "java.lang.Integer";
			case "long" -> "java.lang.Long";
			case "float" -> "java.lang.Float";
			case "double" -> "java.lang.Double";
			default -> "java.lang.Character";
			};
			resolved = resolver.apply(name);
		}
		return new Resolved(name, resolved);
	}

	private static Class<?> primitive(final String name) {
		return switch (name) {
		case "boolean" -> boolean.class;
		case "byte" -> byte.class;
		case "short" -> short.class;
		case "int" -> int.class;
		case "long" -> long.class;
		case "float" -> float.class;
		case "double" -> double.class;
		case "char" -> char.class;
		default -> null;
		};
	}

	private boolean take(final char expected) {
		space();
		if (position < text.length() && text.charAt(position) == expected) {
			position++;
			return true;
		}
		return false;
	}

	private void space() {
		while (position < text.length() && Character.isWhitespace(text.charAt(position))) {
			position++;
		}
	}

	private IllegalArgumentException invalid() {
		return new IllegalArgumentException("Use fully qualified JSON value types, Map<String, T>, List<T> or arrays; "
				+ "raw collections, wildcards and source expressions are not supported (position " + position + ")");
	}

	private record Parameterized(Class<?> raw, Type[] arguments) implements ParameterizedType {
		@Override
		public Type[] getActualTypeArguments() {
			return arguments.clone();
		}

		@Override
		public Type getRawType() {
			return raw;
		}

		@Override
		public Type getOwnerType() {
			return raw.getDeclaringClass();
		}
	}

	private record Array(Type component) implements GenericArrayType {
		@Override
		public Type getGenericComponentType() {
			return component;
		}
	}
}
