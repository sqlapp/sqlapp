/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql;

import dev.sqlapp.data.db.dialect.mysql.MySqlTinyInt1Mapping;
import dev.sqlapp.data.db.dialect.mysql.util.MySql565SqlBuilder;

/**
 * OceanBase 4.3 and later 4.x MySQL-mode tenant: {@link OceanBaseMySql42} with
 * INVISIBLE columns and MySQL-compatible temporary tables, which the staging
 * bulk upsert and Transform models use.
 */
public class OceanBaseMySql43 extends OceanBaseMySql42 {
	private static final long serialVersionUID = 1L;

	/** Creates the OceanBase 4.3+ MySQL-mode dialect. */
	public OceanBaseMySql43() {
		this(MySqlTinyInt1Mapping.BOOLEAN);
	}

	/**
	 * Creates the OceanBase 4.3+ MySQL-mode dialect with the requested TINYINT(1)
	 * mapping.
	 *
	 * @param mapping TINYINT(1) mapping
	 */
	public OceanBaseMySql43(final MySqlTinyInt1Mapping mapping) {
		super(mapping);
	}

	@Override
	public MySql565SqlBuilder createSqlBuilder() {
		return new MySql565SqlBuilder(this);
	}
}
