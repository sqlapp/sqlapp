/* Copyright (C) 2026-2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.h2.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.h2.H2_220;
import dev.sqlapp.data.schemas.NullsDistinct;

/** Null treatment shared by UNIQUE constraints and indexes. */
final class H2NullsDistinct {
	private H2NullsDistinct() {
	}

	/**
	 * Returns the native clause, or null when nothing needs to be emitted. Before
	 * H2 2.2 only the implicit {@code NULLS DISTINCT} behavior exists, so it is
	 * accepted without a clause and other policies are rejected.
	 */
	static String clause(Dialect dialect, NullsDistinct policy) {
		if (policy == null) {
			return null;
		}
		if (dialect instanceof H2_220) {
			return policy.getSqlValue();
		}
		if (policy == NullsDistinct.Distinct) {
			return null;
		}
		throw new IllegalArgumentException(policy.getSqlValue() + " requires H2 2.2 or later");
	}
}
