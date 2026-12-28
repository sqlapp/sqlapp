/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractSqlFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.ColumnPrivilege;

public final class TiDbUnsupportedColumnPrivilegeFactory extends AbstractSqlFactory<ColumnPrivilege, MySqlSqlBuilder> {
	@Override
	public List<SqlOperation> createSql(ColumnPrivilege privilege) {
		throw new UnsupportedOperationException("TiDB column privileges require TiDB 8.5.6 or later; "
				+ "supply the full release including the patch version when resolving an offline dialect");
	}
}
