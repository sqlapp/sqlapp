/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hsql.sql;

import dev.sqlapp.data.db.dialect.hsql.util.HsqlSqlBuilder;
import dev.sqlapp.data.db.sql.StandardAlterSequenceFactory;

/** HSQLDB ALTER SEQUENCE. HSQLDB has no CACHE clause; CREATE ignores it too. */
public class HsqlAlterSequenceFactory extends StandardAlterSequenceFactory<HsqlSqlBuilder> {
	@Override
	protected boolean isCacheAlterable() {
		return false;
	}
}
