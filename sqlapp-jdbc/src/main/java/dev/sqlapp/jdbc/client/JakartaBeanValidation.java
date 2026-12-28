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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.ValidationException;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import jakarta.validation.groups.Default;
import jakarta.validation.metadata.BeanDescriptor;
import jakarta.validation.metadata.ContainerElementTypeDescriptor;
import jakarta.validation.metadata.PropertyDescriptor;

/**
 * Isolated Jakarta Bean Validation (3.x) session implementation; only loaded
 * when Bean Validation is actually executed.
 */
final class JakartaBeanValidation implements ImportValueValidator.Session {

	private static final Comparator<ConstraintViolation<?>> ORDER = Comparator
			.<ConstraintViolation<?>, String>comparing(
					v -> v.getConstraintDescriptor().getAnnotation().annotationType().getName())
			.thenComparing(v -> nonNull(v.getMessageTemplate())).thenComparing(v -> nonNull(v.getMessage()));

	private final ValidatorFactory ownedFactory;
	private final Validator validator;
	private final Class<?> entityType;
	private final Class<?>[] groups;
	private final Set<String> activeProperties;
	private boolean closed;

	private JakartaBeanValidation(final ValidatorFactory ownedFactory, final Validator validator,
			final Class<?> entityType, final Class<?>[] groups, final Set<String> activeProperties) {
		this.ownedFactory = ownedFactory;
		this.validator = validator;
		this.entityType = entityType;
		this.groups = groups;
		this.activeProperties = activeProperties;
	}

	static ImportValueValidator.Session openDefault(final ImportValueValidator.Context context,
			final Class<?>[] groups) {
		ValidatorFactory factory = null;
		try {
			factory = Validation.buildDefaultValidatorFactory();
			final Validator validator = factory.getValidator();
			return open(context, factory, validator, groups);
		} catch (final ValidationException | NoClassDefFoundError | ExceptionInInitializerError e) {
			closeQuietly(factory, e);
			throw new ImportException("Cannot initialize Jakarta Bean Validation: " + e.getMessage()
					+ "; ensure a Bean Validation 3.x provider (such as Hibernate Validator) and jakarta.el"
					+ " are on the classpath, or pass a Validator configured with ParameterMessageInterpolator"
					+ " via BeanValidation.of(...)", ImportException.Reason.UNSUPPORTED, null, e);
		} catch (final RuntimeException e) {
			closeQuietly(factory, e);
			throw e;
		}
	}

	static ImportValueValidator.Session open(final ImportValueValidator.Context context, final Validator validator,
			final Class<?>[] groups) {
		return open(context, null, validator, groups);
	}

	private static ImportValueValidator.Session open(final ImportValueValidator.Context context,
			final ValidatorFactory ownedFactory, final Validator validator, final Class<?>[] groups) {
		final Class<?>[] effectiveGroups = groups.length == 0 ? new Class<?>[] { Default.class } : groups;
		final Class<?> entityType = context.entityType();
		final BeanDescriptor beanDescriptor;
		try {
			beanDescriptor = validator.getConstraintsForClass(entityType);
		} catch (final ValidationException e) {
			closeQuietly(ownedFactory, e);
			throw new ImportException(
					"Cannot inspect Bean Validation metadata for " + entityType.getName() + ": " + e.getMessage(),
					ImportException.Reason.UNSUPPORTED, null, e);
		}
		if (beanDescriptor.findConstraints().unorderedAndMatchingGroups(effectiveGroups).hasConstraints()) {
			closeQuietly(ownedFactory, null);
			throw ImportColumns.unsupported("Class-level Bean Validation constraints on " + entityType.getName()
					+ " are not supported by file import; isolate import constraints into a separate validation group");
		}
		final Set<String> activeProperties = new HashSet<>();
		for (final PropertyDescriptor pd : beanDescriptor.getConstrainedProperties()) {
			final String propName = pd.getPropertyName();
			if (context.nonColumnProperties().contains(propName)) {
				continue;
			}
			final boolean hasDirect = pd.findConstraints().unorderedAndMatchingGroups(effectiveGroups).hasConstraints();
			final boolean cascaded = pd.isCascaded();
			final boolean hasContainer = hasContainerConstraints(pd.getConstrainedContainerElementTypes(),
					effectiveGroups);
			if (!hasDirect && !cascaded && !hasContainer) {
				continue;
			}
			if (!context.propertyTypes().containsKey(propName)) {
				closeQuietly(ownedFactory, null);
				throw ImportColumns.unsupported("Constrained property '" + propName + "' on " + entityType.getName()
						+ " is not a mapped column property (for example a getter-only cross-field constraint or"
						+ " property name mismatch); isolate it in another validation group");
			}
			if (cascaded || hasContainer) {
				closeQuietly(ownedFactory, null);
				throw ImportColumns.unsupported(
						"Cascading (@Valid) or container-element Bean Validation constraints on mapped property '"
								+ propName + "' of " + entityType.getName() + " are not supported");
			}
			activeProperties.add(propName);
		}
		return new JakartaBeanValidation(ownedFactory, validator, entityType, effectiveGroups, activeProperties);
	}

	private static boolean hasContainerConstraints(final Set<ContainerElementTypeDescriptor> elements,
			final Class<?>[] effectiveGroups) {
		if (elements == null || elements.isEmpty()) {
			return false;
		}
		for (final ContainerElementTypeDescriptor element : elements) {
			if (element.isCascaded()
					|| element.findConstraints().unorderedAndMatchingGroups(effectiveGroups).hasConstraints()
					|| hasContainerConstraints(element.getConstrainedContainerElementTypes(), effectiveGroups)) {
				return true;
			}
		}
		return false;
	}

	@Override
	public boolean appliesTo(final String propertyName) {
		return activeProperties.contains(propertyName);
	}

	@Override
	public void validate(final String propertyName, final Object value, final Consumer<String> violations) {
		final Set<? extends ConstraintViolation<?>> result = validator.validateValue(entityType, propertyName, value,
				groups);
		if (result.isEmpty()) {
			return;
		}
		if (result.size() == 1) {
			violations.accept(nonNull(result.iterator().next().getMessage()));
			return;
		}
		final List<ConstraintViolation<?>> sorted = new ArrayList<>(result);
		sorted.sort(ORDER);
		for (final ConstraintViolation<?> violation : sorted) {
			violations.accept(nonNull(violation.getMessage()));
		}
	}

	@Override
	public void close() {
		if (!closed && ownedFactory != null) {
			closed = true;
			ownedFactory.close();
		}
	}

	private static void closeQuietly(final ValidatorFactory factory, final Throwable primary) {
		if (factory != null) {
			try {
				factory.close();
			} catch (final RuntimeException suppressed) {
				if (primary != null) {
					primary.addSuppressed(suppressed);
				}
			}
		}
	}

	private static String nonNull(final String text) {
		return text == null ? "" : text;
	}
}
