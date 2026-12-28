/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata;

import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Recognizes the access errors of the privileged {@code oceanbase} catalog. */
final class OceanBaseMySqlCatalogAccess {
	/** ER_TABLEACCESS_DENIED_ERROR and ER_DBACCESS_DENIED_ERROR. */
	private static final Set<Integer> DENIED = Set.of(1142, 1044);

	private OceanBaseMySqlCatalogAccess() {
	}

	/**
	 * @param error a failure of a catalog query
	 * @return whether it, a cause or a chained SQL exception denies access
	 */
	static boolean isDenied(final Throwable error) {
		return isDenied(error, Collections.newSetFromMap(new IdentityHashMap<>()));
	}

	private static boolean isDenied(final Throwable error, final Set<Throwable> seen) {
		if (error == null || !seen.add(error))
			return false;
		if (error instanceof SQLException sql) {
			if (DENIED.contains(sql.getErrorCode()))
				return true;
			if (isDenied(sql.getNextException(), seen))
				return true;
		}
		return isDenied(error.getCause(), seen);
	}
}
