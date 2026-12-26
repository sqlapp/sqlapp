/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb;

import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;

/** TiDB 8.5.6 and later 8.x releases add enforced column-level privileges. */
public class TiDb856 extends TiDb76 {
	private static final long serialVersionUID = 1L;

	public TiDb856() { super(); }
	public TiDb856(MySqlTinyInt1Mapping mapping) { super(mapping); }
	public TiDb856(MySqlTinyInt1Mapping mapping, String clusterId, boolean extendedOptions) {
		super(mapping, clusterId, extendedOptions);
	}
	public TiDb856(MySqlTinyInt1Mapping mapping, String clusterId, boolean extendedOptions, boolean assumeWritesStopped) {
		super(mapping, clusterId, extendedOptions, assumeWritesStopped);
	}
}
