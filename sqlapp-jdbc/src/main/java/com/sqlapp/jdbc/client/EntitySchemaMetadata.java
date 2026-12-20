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

package com.sqlapp.jdbc.client;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.TableReader;
import com.sqlapp.data.schemas.Table;

/**
 * Resolves missing setup from the existing dialect readers, never from Java
 * type guesses.
 */
final class EntitySchemaMetadata {
	private EntitySchemaMetadata() {
	}

	static List<Table> read(final Connection connection, final Dialect dialect,
			final Collection<EntityMapping<?>> mappings) throws SQLException {
		final String currentCatalog = connection.getCatalog();
		final Map<String, List<EntityMapping<?>>> catalogs = new LinkedHashMap<>();
		for (final EntityMapping<?> mapping : mappings) {
			final String stated = EntityBinding.TableName.of(mapping).catalog();
			final String catalog = stated == null ? currentCatalog : stated;
			catalogs.computeIfAbsent(catalog, key -> new ArrayList<>()).add(mapping);
		}
		final List<Table> tables = new ArrayList<>();
		try {
			for (final var group : catalogs.entrySet()) {
				final var catalogReader = dialect.getCatalogReader();
				final var schemaReader = catalogReader == null ? null : catalogReader.getSchemaReader();
				final TableReader reader = schemaReader == null ? null : schemaReader.getTableReader();
				if (reader == null) {
					throw new MappingException(
							"Dialect " + dialect + " has no table metadata reader; supply schema(...)");
				}
				reader.setCatalogName(group.getKey());
				// Filter table identities before the shared reader loads their details in bulk.
				// Child column/constraint readers inherit the predicate and must remain
				// enabled.
				reader.setReadDbObjectPredicate((object, owner) -> !(object instanceof Table table)
						|| group.getValue().stream().anyMatch(mapping -> matches(mapping, table)));
				tables.addAll(reader.getAllFull(connection));
			}
			return tables;
		} catch (final MappingException e) {
			throw e;
		} catch (final RuntimeException e) {
			throw new MappingException("Cannot discover Schema metadata for "
					+ mappings.stream().map(mapping -> mapping.type().getName()).toList()
					+ "; check metadata permissions and dialect support, or supply schema(...)", e);
		}
	}

	private static boolean matches(final EntityMapping<?> mapping, final Table table) {
		final EntityBinding.TableName stated = EntityBinding.TableName.of(mapping);
		final boolean nameMatches = stated.name() == null
				? EntityBinding.snakeCase(mapping.type().getSimpleName()).equalsIgnoreCase(table.getName())
						|| mapping.type().getSimpleName().equalsIgnoreCase(table.getName())
				: stated.name().equalsIgnoreCase(table.getName());
		return nameMatches && (stated.schema() == null || stated.schema().equalsIgnoreCase(table.getSchemaName()))
				&& (stated.catalog() == null || stated.catalog().equalsIgnoreCase(table.getCatalogName()));
	}
}
