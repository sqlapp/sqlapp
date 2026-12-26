/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;

import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.AbstractDbObjectCollection;
import dev.sqlapp.data.schemas.Catalog;

/**
 * Roles, users and tablespaces belong to the whole cluster, not to one
 * database. As in pg_dump, the SQL of one catalog leaves them out: creating or
 * dropping them would touch the other databases of the server. Their SQL is
 * generated from the objects themselves.
 */
final class PostgresClusterObjects {

	private PostgresClusterObjects() {
	}

	/** Whether the SQL of a catalog leaves the collection out. */
	static boolean leftOut(final AbstractDbObjectCollection<?> collection, final SqlFactoryRegistry registry) {
		if (collection.isEmpty()) {
			return false;
		}
		final Object factory = registry.getSqlFactory(collection.iterator().next(), SqlType.CREATE);
		return factory instanceof AbstractPostgresCreatePrincipalFactory
				|| factory instanceof PostgresCreateTableSpaceFactory;
	}

	/** Clears the collections that are left out of a copy of a catalog. */
	static void strip(final Catalog copy, final SqlFactoryRegistry registry) {
		for (final AbstractDbObjectCollection<?> collection : List.<AbstractDbObjectCollection<?>>of(copy.getRoles(),
				copy.getUsers(), copy.getTableSpaces())) {
			if (leftOut(collection, registry)) {
				collection.clear();
			}
		}
	}
}
