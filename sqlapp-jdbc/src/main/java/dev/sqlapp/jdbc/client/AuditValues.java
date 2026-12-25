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

import java.lang.annotation.Annotation;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

import dev.sqlapp.data.converter.Converters;
import dev.sqlapp.data.db.datatype.DataType;
import dev.sqlapp.data.db.datatype.DbDataType;
import dev.sqlapp.data.db.datatype.PrecisionProperties;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.jdbc.client.EntityBinding.Candidate;
import dev.sqlapp.jdbc.client.EntityBinding.PropertyBinding;
import dev.sqlapp.jdbc.client.EntityWriter.WriteFailure;

/**
 * Audit roles of a mapping ({@link DbCreatedAt}, {@link DbUpdatedAt},
 * {@link DbCreatedBy}, {@link DbUpdatedBy}) and the values that one object
 * write assigns. Every object write path resolves its audit values here.
 */
final class AuditValues {

	/** An audit role. */
	enum Role {
		CREATED_AT(DbCreatedAt.class, true, true), UPDATED_AT(DbUpdatedAt.class, false, true),
		CREATED_BY(DbCreatedBy.class, true, false), UPDATED_BY(DbUpdatedBy.class, false, false);

		private final Class<? extends Annotation> annotation;
		/** Set by inserts only, and only when the property is null. */
		final boolean created;
		/** A time rather than an actor. */
		final boolean timestamp;

		Role(final Class<? extends Annotation> annotation, final boolean created, final boolean timestamp) {
			this.annotation = annotation;
			this.created = created;
			this.timestamp = timestamp;
		}

		String label() {
			return "@" + annotation.getSimpleName();
		}

		private AuditSource source(final Annotation annotation) {
			return switch (annotation) {
			case final DbCreatedAt a -> a.source();
			case final DbUpdatedAt a -> a.source();
			case final DbCreatedBy a -> a.source();
			case final DbUpdatedBy a -> a.source();
			default -> throw new IllegalArgumentException(String.valueOf(annotation));
			};
		}
	}

	/** The audit role of one property. */
	record Audit(Role role, AuditSource source) {
		boolean application() {
			return source == AuditSource.APPLICATION;
		}
	}

	private static final Set<Class<?>> TIMESTAMP_TYPES = Set.of(Instant.class, OffsetDateTime.class,
			LocalDateTime.class);
	private static final Set<Class<?>> ACTOR_TYPES = Set.of(String.class, java.util.UUID.class, Byte.class, Short.class,
			Integer.class, Long.class, BigInteger.class, BigDecimal.class);

	private final Clock clock;
	private final Supplier<?> actorProvider;
	private final Converters converters;

	AuditValues(final Clock clock, final Supplier<?> actorProvider, final Converters converters) {
		this.clock = Objects.requireNonNull(clock, "clock");
		this.actorProvider = actorProvider;
		this.converters = Objects.requireNonNull(converters, "converters");
	}

	// ---- mapping
	// ------------------------------------------------------------------

	/**
	 * The effective audit role of each property, by property name. A programmatic
	 * setting replaces the annotations of its role.
	 */
	static Map<String, Audit> roles(final EntityMapping<?> mapping, final List<Candidate> candidates) {
		final String type = mapping.type().getName();
		final Map<String, Audit> roles = new LinkedHashMap<>();
		for (final Role role : Role.values()) {
			final EntityMapping.AuditSetting stated = mapping.audits().get(role);
			final String property;
			final AuditSource source;
			if (stated != null) {
				if (candidates.stream().noneMatch(c -> c.name().equals(stated.property()))) {
					throw new MappingException("Unknown property " + stated.property() + " in the mapping of " + type);
				}
				property = stated.property();
				source = stated.source();
			} else {
				final List<Candidate> annotated = candidates.stream()
						.filter(c -> c.element().isAnnotationPresent(role.annotation)).toList();
				if (annotated.isEmpty()) {
					continue;
				}
				if (annotated.size() > 1) {
					throw new MappingException(type + " has more than one " + role.label() + " property: "
							+ annotated.stream().map(Candidate::name).toList());
				}
				property = annotated.get(0).name();
				source = role.source(annotated.get(0).element().getAnnotation(role.annotation));
			}
			final Audit previous = roles.put(property, new Audit(role, source));
			if (previous != null) {
				throw new MappingException("Property " + type + "." + property + " combines the audit roles "
						+ previous.role().label() + " and " + role.label() + "; use a separate property for each role");
			}
		}
		return roles;
	}

	/** Validates a mapped audit property. */
	static void check(final Class<?> type, final PropertyBinding property) {
		final Audit audit = property.audit();
		final String label = audit.role().label() + " property " + type.getName() + "." + property.name();
		if (property.javaType().isPrimitive()) {
			throw new MappingException(label + " is a primitive, whose default value cannot mean unset; use "
					+ EntityBinding.boxed(property.javaType()).getSimpleName());
		}
		if (property.key() || property.version() || property.generated() || !property.writable()) {
			throw new MappingException(label + " maps " + property.column().getName()
					+ ", which is a key, version, generated or computed column; map an ordinary column");
		}
		if (!(audit.role().timestamp ? TIMESTAMP_TYPES : ACTOR_TYPES).contains(property.javaType())) {
			throw new MappingException(label + " must be "
					+ (audit.role().timestamp ? "an Instant, OffsetDateTime or LocalDateTime"
							: "a String, UUID, Byte, Short, Integer, Long, BigInteger or BigDecimal")
					+ ", not " + property.javaType().getName());
		}
		if (!audit.application()) {
			return;
		}
		if (audit.role().timestamp) {
			final DataType expected = property.javaType() == LocalDateTime.class ? DataType.TIMESTAMP
					: DataType.TIMESTAMP_WITH_TIMEZONE;
			final DataType actual = property.column().getDataType();
			if (actual != expected) {
				throw new MappingException(label + " maps " + property.column().getName() + " of type " + actual
						+ "; a " + property.javaType().getSimpleName() + " set by the application needs a " + expected
						+ " column, so that the value written is the value stored."
						+ " Use AuditSource.DATABASE when the database sets the column");
			}
		}
		if (!type.isRecord() && !property.canAssign()) {
			throw new MappingException(label + " has no setter or non-final field, so the value written cannot be set");
		}
	}

	// ---- values of one call
	// ------------------------------------------------------

	/** Whether the operation assigns the application value of the property. */
	private static boolean assigns(final WriteOperation operation, final Audit audit) {
		return audit.application()
				&& (operation == WriteOperation.INSERT || operation == WriteOperation.UPDATE && !audit.role().created);
	}

	/**
	 * One input of a write: its binding, its operation and the created values it
	 * supplies, by property.
	 */
	record Input(EntityBinding binding, WriteOperation operation, Function<PropertyBinding, Object> supplied) {

		static Input of(final EntityBinding binding, final WriteOperation operation, final Object entity) {
			return new Input(binding, operation, property -> property.get(entity));
		}
	}

	/**
	 * Takes the time and the actor once for a write call, before its connection is
	 * acquired. The clock and the actor provider are called only when an input
	 * needs their value.
	 */
	Capture capture(final EntityBinding binding, final WriteOperation operation, final List<?> inputs) {
		if (!binding.hasApplicationAudit()) {
			return Capture.NONE;
		}
		return capture(inputs.stream().map(input -> Input.of(binding, operation, input)).toList());
	}

	/**
	 * Takes the time and the actor once for the inputs, such as those of a tree
	 * root batch, calling the clock and the provider only when an input needs them.
	 */
	Capture capture(final List<Input> inputs) {
		boolean time = false;
		final Map<PropertyBinding, String> actorProperties = new LinkedHashMap<>();
		for (final Input input : inputs) {
			for (final PropertyBinding property : input.binding().audited()) {
				final Audit audit = property.audit();
				if (!assigns(input.operation(), audit)
						|| audit.role().created && input.supplied().apply(property) != null) {
					continue;
				}
				if (audit.role().timestamp) {
					time = true;
				} else {
					actorProperties.put(property, input.binding().type().getName() + "." + property.name());
				}
			}
		}
		Instant now = null;
		ZoneId zone = null;
		if (time) {
			try {
				now = Objects.requireNonNull(clock.instant(), "auditClock returned a null instant");
				zone = clock.getZone();
			} catch (final RuntimeException e) {
				throw new WriteFailure(WriteException.Reason.INVALID_INPUT, "The audit clock failed: " + e, e);
			}
		}
		final Map<PropertyBinding, Object> actors = new LinkedHashMap<>();
		if (!actorProperties.isEmpty()) {
			final List<String> names = List.copyOf(actorProperties.values());
			if (actorProvider == null) {
				throw new WriteFailure(WriteException.Reason.INVALID_INPUT, "The write records the actor in " + names
						+ "; configure SqlappJdbcClient.Builder.auditActorProvider(...)", null);
			}
			final Object actor;
			try {
				actor = actorProvider.get();
			} catch (final RuntimeException e) {
				throw new WriteFailure(WriteException.Reason.INVALID_INPUT, "The audit actor provider failed: " + e, e);
			}
			if (actor == null) {
				throw new WriteFailure(WriteException.Reason.INVALID_INPUT, "The audit actor provider returned null;"
						+ " the write records the actor in " + names + " and none is invented", null);
			}
			actorProperties.forEach((property, name) -> {
				Object value;
				try {
					value = converters.convertObject(actor, property.javaType());
				} catch (final RuntimeException e) {
					value = null;
				}
				if (value == null) {
					throw new WriteFailure(WriteException.Reason.INVALID_INPUT,
							"The audit actor " + actor.getClass().getName() + " cannot be converted to the "
									+ property.javaType().getSimpleName() + " of " + name,
							null);
				}
				actors.put(property, value);
			});
		}
		return new Capture(now, zone, actors);
	}

	/**
	 * The fractional seconds digits of every application timestamp of the bindings,
	 * resolved before anything is executed.
	 */
	static Map<PropertyBinding, Integer> digits(final java.util.Collection<EntityBinding> bindings,
			final Dialect dialect) {
		final Map<PropertyBinding, Integer> digits = new java.util.HashMap<>();
		for (final EntityBinding binding : bindings) {
			for (final PropertyBinding property : binding.audited()) {
				if (property.audit().application() && property.audit().role().timestamp) {
					digits.put(property, fractionalDigits(binding, property, dialect));
				}
			}
		}
		return digits;
	}

	/** The time and the actor of one write call or tree root batch. */
	static final class Capture {
		static final Capture NONE = new Capture(null, null, Map.of());

		private final Instant now;
		private final ZoneId zone;
		private final Map<PropertyBinding, Object> actors;

		private Capture(final Instant now, final ZoneId zone, final Map<PropertyBinding, Object> actors) {
			this.now = now;
			this.zone = zone;
			this.actors = actors;
		}

		/**
		 * The audit values of every input by column, as they are bound, written back
		 * and reported. Nothing is executed or changed when a precision is unknown.
		 */
		List<Map<String, Object>> values(final EntityBinding binding, final WriteOperation operation,
				final Dialect dialect, final List<?> inputs) {
			if (this == NONE) {
				return java.util.Collections.nCopies(inputs.size(), Map.of());
			}
			final Map<PropertyBinding, Integer> digits = digits(List.of(binding), dialect);
			return inputs.stream().map(input -> values(Input.of(binding, operation, input), digits)).toList();
		}

		/** The audit values of one input by column. */
		Map<String, Object> values(final Input input, final Map<PropertyBinding, Integer> digits) {
			final Map<String, Object> values = new LinkedHashMap<>();
			for (final PropertyBinding property : input.binding().audited()) {
				final Audit audit = property.audit();
				if (!assigns(input.operation(), audit)) {
					continue;
				}
				final Object current = audit.role().created ? input.supplied().apply(property) : null;
				final Object value;
				if (audit.role().timestamp) {
					value = round(current != null ? current : now(property.javaType()), digits.get(property));
				} else {
					value = current != null ? current : actors.get(property);
				}
				values.put(property.column().getName(), value);
			}
			return values;
		}

		private Object now(final Class<?> type) {
			if (type == Instant.class) {
				return now;
			}
			return type == OffsetDateTime.class ? OffsetDateTime.ofInstant(now, zone)
					: LocalDateTime.ofInstant(now, zone);
		}
	}

	/**
	 * The fractional seconds digits that the column stores: its declared length, at
	 * most the maximum of the dialect type, or else the default of the dialect
	 * type.
	 */
	static int fractionalDigits(final EntityBinding binding, final PropertyBinding property, final Dialect dialect) {
		final Column column = property.column();
		final DbDataType<?> type = dialect.getDbDataType(column);
		Integer max = null;
		Integer defaultDigits = null;
		if (type instanceof final PrecisionProperties<?> precision) {
			max = precision.getMaxPrecision();
			defaultDigits = precision.getDefaultPrecision();
		}
		Long digits = column.getLength() != null ? column.getLength()
				: defaultDigits == null ? null : defaultDigits.longValue();
		if (digits == null) {
			throw new WriteFailure(WriteException.Reason.UNSUPPORTED, "The fractional seconds of "
					+ binding.tableIdentity() + "." + column.getName() + " are unknown for " + dialect
					+ ", so the audit time written could differ from the one stored; declare them in the Schema,"
					+ " for example with @DbColumn(scale = 6)", null);
		}
		if (max != null && digits > max) {
			digits = max.longValue();
		}
		return (int) Math.max(0, Math.min(9, digits));
	}

	/**
	 * Rounds half up to the digits, carrying into the next second, so that the
	 * database stores the value as it is bound.
	 */
	static Object round(final Object value, final int digits) {
		long unit = 1;
		for (int i = digits; i < 9; i++) {
			unit *= 10;
		}
		final int nanos = switch (value) {
		case final Instant v -> v.getNano();
		case final OffsetDateTime v -> v.getNano();
		case final LocalDateTime v -> v.getNano();
		default -> throw new IllegalArgumentException("Not an audit time: " + value.getClass().getName());
		};
		final long delta = (nanos + unit / 2) / unit * unit - nanos;
		if (delta == 0) {
			return value;
		}
		return switch (value) {
		case final Instant v -> v.plusNanos(delta);
		case final OffsetDateTime v -> v.plusNanos(delta);
		default -> ((LocalDateTime) value).plusNanos(delta);
		};
	}
}
