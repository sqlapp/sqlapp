/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import java.util.Objects;

import jakarta.validation.Validator;

/**
 * Jakarta Bean Validation (3.x) adapter for
 * {@link FileImport#valueValidator(ImportValueValidator)}.
 * <p>
 * Uses {@code Validator.validateValue(...)} on mapped properties present in the
 * imported file(s) so omitted columns keep their existing values on update and
 * database defaults on insert.
 * </p>
 */
public final class BeanValidation {

	private BeanValidation() {
	}

	/**
	 * Validates with {@code Validation.buildDefaultValidatorFactory()} and the
	 * given validation groups (defaults to
	 * {@code jakarta.validation.groups.Default} when empty).
	 * <p>
	 * The factory is created when validation starts and closed when validation
	 * ends, so an abandoned {@link FileImport} does not leak resources and a
	 * {@link FileImport} may be reused.
	 * </p>
	 */
	public static ImportValueValidator defaults(final Class<?>... groups) {
		final Class<?>[] copy = copyGroups(groups);
		return context -> openDefault(context, copy);
	}

	/**
	 * Validates with a caller-supplied {@link Validator} (borrowed, never closed)
	 * and the given validation groups (defaults to
	 * {@code jakarta.validation.groups.Default} when empty).
	 */
	public static ImportValueValidator of(final Validator validator, final Class<?>... groups) {
		Objects.requireNonNull(validator, "validator");
		final Class<?>[] copy = copyGroups(groups);
		return context -> JakartaBeanValidation.open(context, validator, copy);
	}

	private static ImportValueValidator.Session openDefault(final ImportValueValidator.Context context,
			final Class<?>[] groups) {
		try {
			Class.forName("jakarta.validation.Validation", false, BeanValidation.class.getClassLoader());
			return JakartaBeanValidation.openDefault(context, groups);
		} catch (final ClassNotFoundException | NoClassDefFoundError | ExceptionInInitializerError e) {
			throw new ImportException(
					"Jakarta Bean Validation API or provider is not available on the classpath: " + e.getMessage()
							+ "; add jakarta.validation:jakarta.validation-api (3.x), a Bean Validation provider"
							+ " (such as Hibernate Validator), and jakarta.el (or pass a Validator configured with"
							+ " ParameterMessageInterpolator via BeanValidation.of(...))",
					ImportException.Reason.UNSUPPORTED, null, e);
		}
	}

	private static Class<?>[] copyGroups(final Class<?>[] groups) {
		Objects.requireNonNull(groups, "groups");
		final Class<?>[] copy = groups.clone();
		for (final Class<?> group : copy) {
			Objects.requireNonNull(group, "group");
		}
		return copy;
	}
}
