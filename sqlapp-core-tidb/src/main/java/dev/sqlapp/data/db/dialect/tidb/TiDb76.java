/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb;

import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;

/**
 * TiDB 7.6 and later. TiDB 7.6 adds
 * {@code information_schema.TIDB_CHECK_CONSTRAINTS}, which names the table of
 * each CHECK constraint, so CHECK constraints are read in one query.
 */
public class TiDb76 extends TiDb75 {
	private static final long serialVersionUID = 1L;

	/** Creates the TiDB dialect. */
	public TiDb76() {
		this(MySqlTinyInt1Mapping.BOOLEAN);
	}

	/**
	 * Creates the TiDB dialect with the requested TINYINT(1) mapping.
	 *
	 * @param mapping TINYINT(1) mapping
	 */
	public TiDb76(final MySqlTinyInt1Mapping mapping) {
		super(mapping);
	}

	/** Creates a dialect with an explicitly configured maintenance target identity. */
	public TiDb76(final MySqlTinyInt1Mapping mapping, final String maintenanceClusterId) {
		super(mapping, maintenanceClusterId);
	}

	public TiDb76(final MySqlTinyInt1Mapping mapping, final String maintenanceClusterId, boolean readExtendedTableOptions) {
		super(mapping, maintenanceClusterId, readExtendedTableOptions);
	}

	public TiDb76(final MySqlTinyInt1Mapping mapping, final String maintenanceClusterId,
			boolean readExtendedTableOptions, boolean assumeWritesStopped) {
		super(mapping, maintenanceClusterId, readExtendedTableOptions, assumeWritesStopped);
	}
}
