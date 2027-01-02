/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.dbtest;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;

import javax.sql.DataSource;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.CatalogReader;
import dev.sqlapp.data.db.metadata.SchemaReader;
import dev.sqlapp.data.db.metadata.TableReader;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

/**
 * Metadata of the tables that the data sets of one {@code DataSource} use. Nothing
 * here refers to the {@code DataSource}, so it can be collected.
 */
final class MetadataCache {

	/** Compares the {@code DataSource} by identity without keeping it. */
	private static final class Key extends WeakReference<DataSource> {
		private final int hash;

		Key(final DataSource dataSource, final ReferenceQueue<DataSource> queue) {
			super(dataSource, queue);
			this.hash = System.identityHashCode(dataSource);
		}

		@Override
		public int hashCode() {
			return hash;
		}

		@Override
		public boolean equals(final Object other) {
			if (this == other) {
				return true;
			}
			final DataSource mine = get();
			return mine != null && other instanceof final Key key && key.get() == mine;
		}
	}

	private static final ReferenceQueue<DataSource> QUEUE = new ReferenceQueue<>();
	private static final Map<Key, MetadataCache> CACHES = new HashMap<>();

	static MetadataCache of(final DataSource dataSource) {
		synchronized (CACHES) {
			for (Object stale = QUEUE.poll(); stale != null; stale = QUEUE.poll()) {
				CACHES.remove(stale);
			}
			return CACHES.computeIfAbsent(new Key(dataSource, QUEUE), key -> new MetadataCache());
		}
	}

	static int size() {
		synchronized (CACHES) {
			for (Object stale = QUEUE.poll(); stale != null; stale = QUEUE.poll()) {
				CACHES.remove(stale);
			}
			return CACHES.size();
		}
	}

	/** An unqualified name means a different table in another current schema. */
	private record Lookup(String catalog, String schema, String name) {
	}

	private record Identity(String catalog, String schema, String name) {
		static Identity of(final Table table) {
			return new Identity(table.getCatalogName(), table.getSchemaName(), table.getName());
		}
	}

	private final Map<Lookup, Table> names = new HashMap<>();
	private final Map<Identity, Table> tables = new HashMap<>();
	/**
	 * Holds all tables, also those read at different times, because a foreign key
	 * finds its table through the common parent.
	 */
	private final Map<String, Catalog> catalogs = new HashMap<>();
	/**
	 * Set when no second connection was available, for example with a pool of one. Each
	 * attempt can wait for the timeout of the pool, so it is not repeated.
	 */
	private volatile boolean singleConnection;

	boolean isSingleConnection() {
		return singleConnection;
	}

	void markSingleConnection() {
		singleConnection = true;
	}

	synchronized void clear() {
		names.clear();
		tables.clear();
		catalogs.clear();
	}

	/** Resolves names as written in the files. Reads metadata only for unknown ones. */
	synchronized Map<String, Table> resolve(final Connection connection, final Dialect dialect,
			final Collection<String> requested) throws SQLException {
		final CatalogReader reader = dialect.getCatalogReader();
		final SchemaReader schemas = reader == null ? null : reader.getSchemaReader();
		if (schemas == null || schemas.getTableReader() == null) {
			throw new DbTestException("Dialect " + dialect + " has no table metadata reader");
		}
		final String catalog = reader.getCurrentCatalogName(connection);
		final String schema = schemas.getCurrentSchemaName(connection);
		final Map<String, Table> result = new LinkedHashMap<>();
		final Set<String> unknown = new LinkedHashSet<>();
		for (final String name : requested) {
			final Table table = names.get(new Lookup(catalog, schema, name));
			result.put(name, table);
			if (table == null) {
				unknown.add(name);
			}
		}
		if (unknown.isEmpty()) {
			return result;
		}
		final Map<String, Identity> selected = select(connection, schemas, schema, unknown);
		read(connection, dialect, schemas, selected.values());
		selected.forEach((name, identity) -> {
			final Table table = tables.get(identity);
			names.put(new Lookup(catalog, schema, name), table);
			result.put(name, table);
		});
		return result;
	}

	/** Finds the tables by name: in the current schema first, then in all visible ones. */
	private static Map<String, Identity> select(final Connection connection, final SchemaReader schemas,
			final String schema, final Set<String> requested) {
		final Map<String, Identity> selected = new LinkedHashMap<>();
		if (schema != null) {
			final List<Table> own = list(connection, schemas, schema);
			for (final String name : requested) {
				final List<Table> matches = matches(own, name);
				if (matches.size() == 1) {
					selected.put(name, Identity.of(matches.getFirst()));
				}
			}
			if (selected.size() == requested.size()) {
				return selected;
			}
		}
		final List<Table> all = list(connection, schemas, null);
		for (final String name : requested) {
			if (selected.containsKey(name)) {
				continue;
			}
			final List<Table> matches = matches(all, name);
			if (matches.size() != 1) {
				throw matches.isEmpty()
						? new DataSetException("Table " + name + " does not exist or is not visible. Visible tables: "
								+ names(all, schema))
						: new DataSetException("Table " + name + " is ambiguous; qualify it. Candidates: "
								+ String.join(", ", matches.stream().map(TableRows::displayName).sorted().toList()));
			}
			selected.put(name, Identity.of(matches.getFirst()));
		}
		return selected;
	}

	private static List<Table> list(final Connection connection, final SchemaReader schemas, final String schema) {
		final TableReader reader = schemas.getTableReader();
		reader.setSchemaName(schema);
		return reader.getAll(connection);
	}

	private static String names(final List<Table> tables, final String schema) {
		final List<Table> own = tables.stream().filter(table -> Objects.equals(schema, table.getSchemaName())).toList();
		final List<String> names = (own.isEmpty() ? tables : own).stream()
				.map(own.isEmpty() ? TableRows::displayName : Table::getName).sorted().toList();
		if (names.isEmpty()) {
			return "none";
		}
		final int limit = 30;
		return String.join(", ", names.subList(0, Math.min(limit, names.size())))
				+ (names.size() > limit ? " and " + (names.size() - limit) + " more" : "");
	}

	/** Exact names win over names in another letter case. */
	private static List<Table> matches(final List<Table> tables, final String name) {
		final List<Table> exact = matches(tables, name, String::equals);
		return exact.isEmpty() ? matches(tables, name, String::equalsIgnoreCase) : exact;
	}

	private static List<Table> matches(final List<Table> tables, final String name,
			final BiPredicate<String, String> equal) {
		final List<Table> matches = new ArrayList<>();
		for (final Table table : tables) {
			final String qualified = table.getSchemaName() == null ? table.getName()
					: table.getSchemaName() + "." + table.getName();
			if (equal.test(table.getName(), name) || equal.test(qualified, name)
					|| table.getCatalogName() != null && equal.test(table.getCatalogName() + "." + qualified, name)) {
				matches.add(table);
			}
		}
		return matches;
	}

	/** Reads all missing tables with one set of metadata queries. */
	private void read(final Connection connection, final Dialect dialect, final SchemaReader schemas,
			final Collection<Identity> identities) {
		final Set<Identity> missing = new LinkedHashSet<>(identities);
		missing.removeAll(tables.keySet());
		if (missing.isEmpty()) {
			return;
		}
		final TableReader reader = schemas.getTableReader();
		final Set<String> schemaNames = new LinkedHashSet<>();
		missing.forEach(identity -> schemaNames.add(identity.schema()));
		reader.setSchemaName(schemaNames.size() == 1 ? schemaNames.iterator().next() : null);
		reader.setReadDbObjectPredicate(
				(object, owner) -> !(object instanceof final Table table) || missing.contains(Identity.of(table)));
		for (final Table table : reader.getAllFull(connection)) {
			final Identity identity = Identity.of(table);
			final Catalog catalog = catalogs.computeIfAbsent(table.getCatalogName(), name -> {
				final Catalog created = new Catalog(name);
				created.setDialect(dialect);
				return created;
			});
			Schema parent = catalog.getSchemas().stream()
					.filter(schema -> Objects.equals(schema.getName(), table.getSchemaName())).findFirst().orElse(null);
			if (parent == null) {
				parent = new Schema(table.getSchemaName());
				catalog.getSchemas().add(parent);
			}
			parent.getTables().add(table);
			tables.put(identity, table);
		}
		missing.removeAll(tables.keySet());
		if (!missing.isEmpty()) {
			throw new DbTestException("Cannot read the metadata of "
					+ String.join(", ", missing.stream().map(Identity::name).toList()));
		}
	}
}
