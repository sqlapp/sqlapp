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

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks the property that records the time a row was inserted: an Instant,
 * OffsetDateTime or LocalDateTime, not a primitive.
 * <p>
 * An insert sets it only when the property is null, and an update never changes
 * it. With the default {@link AuditSource#APPLICATION} the client takes the
 * time once per write call or tree root batch from
 * {@link SqlappJdbcClient.Builder#auditClock(java.time.Clock)} and rounds it to
 * the fractional seconds of the column. The value written is set on a mutable
 * entity after the write succeeded and is returned by
 * {@link WriteResult#generatedValuesOf(Object)}. Merge and insertNotExists
 * refuse entities with audit properties.
 * </p>
 * <p>
 * A type has at most one property for each audit role, and a property has at
 * most one role. It must not be a key, version, generated or computed property.
 * Declaring it creates no column default or trigger.
 * </p>
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ ElementType.FIELD, ElementType.RECORD_COMPONENT })
public @interface DbCreatedAt {

	/** Who supplies the value. */
	AuditSource source() default AuditSource.APPLICATION;
}
