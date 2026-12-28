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

/**
 * Who supplies the value of an audit property, such as {@link DbCreatedAt}.
 */
public enum AuditSource {
	/**
	 * The client sets the value: timestamps from
	 * {@link SqlappJdbcClient.Builder#auditClock(java.time.Clock)}, actors from
	 * {@link SqlappJdbcClient.Builder#auditActorProvider(java.util.function.Supplier)}.
	 */
	APPLICATION,
	/**
	 * The database sets the value with a default or trigger. The client leaves the
	 * column out of INSERT and UPDATE, does not read the value back and leaves the
	 * property unchanged; the annotation creates neither the default nor the
	 * trigger.
	 */
	DATABASE
}
