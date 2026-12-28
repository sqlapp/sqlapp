/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.sql;

import java.util.List;
import dev.sqlapp.data.db.dialect.mysql.sql.MySqlGrantRoleMemberFactory;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.schemas.RoleMember;

/** TiDB does not implement GRANT role WITH ADMIN OPTION. */
public final class TiDbGrantRoleMemberFactory extends MySqlGrantRoleMemberFactory {
	@Override
	public List<SqlOperation> createSql(RoleMember member) {
		if (member.isAdmin())
			throw new IllegalArgumentException("TiDB does not support role membership WITH ADMIN OPTION");
		return super.createSql(member);
	}
}
