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

/** How an import changed the target table. */
public enum ImportRoute {
	/** The bulk insert of the database, directly into the target. */
	BULK_INSERT,
	/** A staging table, then one transaction that changes the target. */
	STAGING,
	/** The bulk upsert of the database, which needs no staging table. */
	BULK_UPSERT,
	/** JDBC batches of INSERT, UPDATE or the native UPSERT. */
	JDBC_BATCH
}
