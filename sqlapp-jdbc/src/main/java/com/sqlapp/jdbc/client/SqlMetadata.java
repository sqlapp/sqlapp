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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.CatalogReader;
import com.sqlapp.data.db.metadata.SchemaReader;
import com.sqlapp.data.db.metadata.TableReader;
import com.sqlapp.data.schemas.Catalog;
import com.sqlapp.data.schemas.Schema;
import com.sqlapp.data.schemas.SchemaCollection;
import com.sqlapp.data.schemas.Table;

/**
 * Lazy access to the shared sqlapp database model through dialect metadata
 * readers. Selecting a target performs no I/O. Each {@code get()} acquires a
 * read lease and returns a fresh, mutable, detached snapshot, without caching
 * or DDL. Scope is the connected catalog; the connection's catalog and
 * transaction are never changed. Supported objects and detail depend on the
 * dialect reader and permissions. Requests are immutable and reusable; do not
 * share a transaction-bound client across threads or retain its requests beyond
 * that transaction.
 */
public final class SqlMetadata {
	private final SqlappJdbcClient client;

	SqlMetadata(final SqlappJdbcClient client) {
		this.client = client;
	}

	/** Selects the connected catalog, including all reader-supported contents. */
	public CatalogRequest catalog() {
		return new CatalogRequest(this);
	}

	/** Selects all reader-visible schemas and their supported contents. */
	public SchemasRequest schemas() {
		return new SchemasRequest(this);
	}

	/**
	 * Selects one schema, exact name first, then a unique case-insensitive match.
	 */
	public SchemaRequest schema(final String name) {
		return new SchemaRequest(this, requireName(name));
	}

	/**
	 * Selects one table across visible schemas. Ambiguous names fail; qualify with
	 * {@code schema(name).table(name)}. Names are literal, not patterns or SQL.
	 */
	public TableRequest table(final String name) {
		return new TableRequest(this, null, requireName(name));
	}

	/** A deferred metadata read. Every get performs a new read. */
	public abstract static class Request<T> implements Supplier<T> {
		private final SqlMetadata metadata;
		private final String identity;

		private Request(final SqlMetadata metadata, final String identity) {
			this.metadata = metadata;
			this.identity = identity;
		}

		/** Reads the target now and closes the read lease before returning. */
		@Override
		public final T get() {
			return metadata.client.withConnection(identity, lease -> {
				try {
					final Dialect dialect = metadata.client.dialect(lease);
					final CatalogReader catalogs = dialect.getCatalogReader();
					if (catalogs == null) {
						throw failure("Dialect " + dialect + " has no catalog metadata reader", identity,
								MetadataException.Reason.UNSUPPORTED);
					}
					final String catalog = catalogs.getCurrentCatalogName(lease.connection());
					catalogs.setCatalogName(catalog);
					return read(guardCatalog(lease.connection(), catalog, identity), dialect, catalogs, catalog,
							identity);
				} catch (final MetadataException e) {
					throw e;
				} catch (final SQLException | RuntimeException e) {
					throw new MetadataException("Cannot read " + identity + ": " + e.getMessage(), identity,
							MetadataException.Reason.READ_FAILED, e);
				}
			});
		}

		abstract T read(Connection connection, Dialect dialect, CatalogReader catalogs, String catalog, String identity)
				throws SQLException;
	}

	/** Deferred full-catalog read. */
	public static final class CatalogRequest extends Request<Catalog> {
		private CatalogRequest(final SqlMetadata metadata) {
			super(metadata, "metadata:catalog");
		}

		@Override
		Catalog read(final Connection connection, final Dialect dialect, final CatalogReader catalogs,
				final String catalog, final String identity) {
			// Select before loading details, so another visible catalog is never entered.
			final Catalog selected = select(catalogs.getAll(connection), catalog, Catalog::getName, identity);
			catalogs.setCatalogName(selected.getName());
			catalogs.setReadDbObjectPredicate((object, reader) -> !(object instanceof Catalog item)
					|| Objects.equals(selected.getName(), item.getName()));
			return select(catalogs.getAllFull(connection), selected.getName(), Catalog::getName, identity);
		}
	}

	/** Deferred full-schema collection read. */
	public static final class SchemasRequest extends Request<SchemaCollection> {
		private SchemasRequest(final SqlMetadata metadata) {
			super(metadata, "metadata:schemas");
		}

		@Override
		SchemaCollection read(final Connection connection, final Dialect dialect, final CatalogReader catalogs,
				final String catalog, final String identity) {
			final SchemaReader reader = schemaReader(catalogs, identity);
			final Catalog owner = new Catalog(catalog);
			owner.setDialect(dialect);
			owner.getSchemas().addAll(reader.getAllFull(connection));
			return owner.getSchemas();
		}
	}

	/**
	 * Deferred schema read; can be narrowed to one table without reading the
	 * schema.
	 */
	public static final class SchemaRequest extends Request<Schema> {
		private final SqlMetadata metadata;
		private final String name;

		private SchemaRequest(final SqlMetadata metadata, final String name) {
			super(metadata, "metadata:schema:" + name);
			this.metadata = metadata;
			this.name = name;
		}

		/** Narrows the request to a table in this schema, without I/O. */
		public TableRequest table(final String name) {
			return new TableRequest(metadata, this.name, requireName(name));
		}

		@Override
		Schema read(final Connection connection, final Dialect dialect, final CatalogReader catalogs,
				final String catalog, final String identity) {
			final SchemaReader reader = schemaReader(catalogs, identity);
			final Schema selected = select(reader.getAll(connection), name, Schema::getName, identity);
			reader.setSchemaName(selected.getName());
			reader.setReadDbObjectPredicate((object, owner) -> !(object instanceof Schema item)
					|| Objects.equals(selected.getName(), item.getName()));
			final Schema result = select(reader.getAllFull(connection), selected.getName(), Schema::getName, identity);
			final Catalog owner = new Catalog(catalog);
			owner.setDialect(dialect);
			owner.getSchemas().add(result);
			return result;
		}
	}

	/**
	 * Deferred table read, including columns, keys and other supported table
	 * details.
	 */
	public static final class TableRequest extends Request<Table> {
		private final String schema;
		private final String name;

		private TableRequest(final SqlMetadata metadata, final String schema, final String name) {
			super(metadata, "metadata:table:" + (schema == null ? "" : schema + ".") + name);
			this.schema = schema;
			this.name = name;
		}

		@Override
		Table read(final Connection connection, final Dialect dialect, final CatalogReader catalogs,
				final String catalog, final String identity) {
			final SchemaReader schemas = schemaReader(catalogs, identity);
			final String selectedSchema = schema == null ? null
					: select(schemas.getAll(connection), schema, Schema::getName, identity).getName();
			final TableReader reader = schemas.getTableReader();
			if (reader == null) {
				throw failure("Dialect has no table metadata reader", identity, MetadataException.Reason.UNSUPPORTED);
			}
			reader.setSchemaName(selectedSchema);
			final Table selected = select(reader.getAll(connection), name, Table::getName, identity);
			reader.setReadDbObjectPredicate((object,
					owner) -> !(object instanceof Table item) || Objects.equals(selected.getName(), item.getName())
							&& Objects.equals(selected.getSchemaName(), item.getSchemaName())
							&& Objects.equals(selected.getCatalogName(), item.getCatalogName()));
			final Table result = select(reader.getAllFull(connection), selected.getName(), Table::getName, identity);
			final Catalog owner = new Catalog(result.getCatalogName());
			owner.setDialect(dialect);
			final Schema parent = new Schema(result.getSchemaName());
			owner.getSchemas().add(parent);
			parent.getTables().add(result);
			return result;
		}
	}

	private static SchemaReader schemaReader(final CatalogReader catalogs, final String identity) {
		final SchemaReader reader = catalogs.getSchemaReader();
		if (reader == null) {
			throw failure("Dialect has no schema metadata reader", identity, MetadataException.Reason.UNSUPPORTED);
		}
		return reader;
	}

	private static <T> T select(final List<T> values, final String name, final Function<T, String> names,
			final String identity) {
		List<T> matches = values.stream().filter(value -> Objects.equals(name, names.apply(value))).toList();
		if (matches.isEmpty() && name != null) {
			matches = values.stream().filter(value -> name.equalsIgnoreCase(names.apply(value))).toList();
		}
		if (name == null && matches.isEmpty()) {
			matches = values;
		}
		if (matches.isEmpty()) {
			throw failure("No visible object matches " + identity, identity, MetadataException.Reason.NOT_FOUND);
		}
		if (matches.size() != 1) {
			throw failure("Ambiguous " + identity + "; qualify the schema or use a connection to the intended catalog",
					identity, MetadataException.Reason.AMBIGUOUS);
		}
		return matches.getFirst();
	}

	/**
	 * Native catalog readers set the current catalog, even when it is already
	 * selected.
	 */
	private static Connection guardCatalog(final Connection connection, final String catalog, final String identity) {
		return (Connection) Proxy.newProxyInstance(SqlMetadata.class.getClassLoader(),
				new Class<?>[] { Connection.class }, (proxy, method, arguments) -> {
					if (method.getName().equals("setCatalog")) {
						if (!Objects.equals(catalog, arguments[0])) {
							throw failure(
									"Metadata reading cannot change the connection catalog; use a DataSource"
											+ " connected to the requested catalog",
									identity, MetadataException.Reason.UNSUPPORTED);
						}
						return null;
					}
					try {
						return method.invoke(connection, arguments);
					} catch (final InvocationTargetException e) {
						throw e.getCause();
					}
				});
	}

	private static MetadataException failure(final String message, final String identity,
			final MetadataException.Reason reason) {
		return new MetadataException(message, identity, reason, null);
	}

	private static String requireName(final String name) {
		Objects.requireNonNull(name, "name");
		if (name.isBlank()) {
			throw new IllegalArgumentException("Metadata names must not be blank");
		}
		return name;
	}
}
