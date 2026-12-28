/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb;

import dev.sqlapp.data.db.dialect.Dialect;

/** Explicit operational prerequisite, not a database lock or a detection mechanism. */
public final class TiDbWriteQuiescence {
	/** Recorded in generated plans and executed as a no-op before dependent operations. */
	public static final String ASSERTION_SQL = "DO 0 /* sqlapp TiDB: caller guarantees external writes and DDL stopped,"
			+ " write transactions drained; keep stopped through verification and recovery */";
	private TiDbWriteQuiescence() { }
	public static void require(boolean assumed) {
		if (!assumed) throw new IllegalArgumentException("TiDB requires tidb.assumeWritesStopped=true for this operation. "
				+ "Stop every external writer and DDL source and drain active write transactions before starting; "
				+ "keep them stopped through verification, retry and recovery. sqlapp does not enforce or detect this condition.");
	}
	public static void require(Dialect dialect) {
		require(dialect instanceof TiDb75 tidb && "TiDB".equals(dialect.getProductName()) && tidb.isAssumeWritesStopped());
	}
}
