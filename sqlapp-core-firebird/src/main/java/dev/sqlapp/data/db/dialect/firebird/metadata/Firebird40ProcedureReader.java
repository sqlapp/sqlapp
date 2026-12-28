/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.metadata;

import java.sql.SQLException;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Procedure;
import dev.sqlapp.data.schemas.SqlSecurity;
import dev.sqlapp.jdbc.ExResultSet;

/** Reads SQL SECURITY only on Firebird 4.0 and later. */
public class Firebird40ProcedureReader extends Firebird30ProcedureReader {
	protected Firebird40ProcedureReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected Procedure createProcedure(ExResultSet rs) throws SQLException {
		Procedure routine = super.createProcedure(rs);
		Object security = rs.getObject("RDB$SQL_SECURITY");
		if (security != null)
			routine.setSqlSecurity(rs.getBoolean("RDB$SQL_SECURITY") ? SqlSecurity.Definer : SqlSecurity.Invoker);
		return routine;
	}
}
