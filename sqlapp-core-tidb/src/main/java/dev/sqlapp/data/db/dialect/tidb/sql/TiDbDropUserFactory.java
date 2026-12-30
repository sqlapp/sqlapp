/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

/** Drops TiDB user accounts. */
public class TiDbDropUserFactory extends TiDbCreateUserFactory {
	@Override
	protected boolean isCreate() {
		return false;
	}
}
