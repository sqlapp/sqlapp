/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.jdbc.client;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Reads a flat parameter source without applying entity column mappings. */
final class NamedParameters {

	private NamedParameters() {
	}

	static Map<String, Object> read(final Object source) {
		Objects.requireNonNull(source, "parameters");
		final Map<String, Object> values = new LinkedHashMap<>();
		if (source instanceof Map<?, ?> map) {
			for (final var entry : map.entrySet()) {
				if (!(entry.getKey() instanceof String name)) {
					throw new IllegalArgumentException("Parameter map keys must be non-null Strings");
				}
				values.put(name, entry.getValue());
			}
			return values;
		}
		final Class<?> type = source.getClass();
		if (type.isRecord()) {
			for (final var component : type.getRecordComponents()) {
				values.put(component.getName(), invoke(source, component.getAccessor()));
			}
		} else {
			final Map<String, Method> getters = new LinkedHashMap<>();
			for (final Method method : type.getMethods()) {
				if (Modifier.isStatic(method.getModifiers()) || method.isBridge() || method.isSynthetic()
						|| method.getParameterCount() != 0 || method.getReturnType() == void.class
						|| method.getDeclaringClass() == Object.class) {
					continue;
				}
				final String name = method.getName();
				final boolean bool = name.startsWith("is") && name.length() > 2
						&& method.getReturnType() == boolean.class;
				if (bool || name.startsWith("get") && name.length() > 3) {
					final String suffix = name.substring(bool ? 2 : 3);
					final String property = suffix.length() > 1 && Character.isUpperCase(suffix.charAt(1))
							&& Character.isUpperCase(suffix.charAt(0)) ? suffix
									: Character.toLowerCase(suffix.charAt(0)) + suffix.substring(1);
					if (bool || !getters.containsKey(property)) {
						getters.put(property, method);
					}
				}
			}
			getters.forEach((name, method) -> values.put(name, invoke(source, method)));
			// Walk from the concrete class so hidden inherited fields do not win.
			for (Class<?> current = type; current != null
					&& current != Object.class; current = current.getSuperclass()) {
				for (final Field field : current.getDeclaredFields()) {
					if (!Modifier.isPublic(field.getModifiers()) || Modifier.isStatic(field.getModifiers())
							|| field.isSynthetic() || values.containsKey(field.getName())) {
						continue;
					}
					try {
						if (!field.canAccess(source)) {
							field.setAccessible(true);
						}
						values.put(field.getName(), field.get(source));
					} catch (final ReflectiveOperationException | RuntimeException e) {
						throw new IllegalArgumentException("Cannot read parameter field " + field.getName(), e);
					}
				}
			}
		}
		if (values.isEmpty()) {
			throw new IllegalArgumentException("Parameter object " + type.getName()
					+ " has no readable properties; use a record, getters, public fields or a Map");
		}
		return values;
	}

	private static Object invoke(final Object source, final Method method) {
		try {
			if (!method.canAccess(source)) {
				method.setAccessible(true);
			}
			return method.invoke(source);
		} catch (final InvocationTargetException e) {
			throw new IllegalArgumentException("Cannot read parameter property with " + method.getName(), e.getCause());
		} catch (final ReflectiveOperationException | RuntimeException e) {
			throw new IllegalArgumentException("Cannot read parameter property with " + method.getName(), e);
		}
	}
}
