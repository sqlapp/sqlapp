/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.metadata;

import java.sql.SQLException;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.ExResultSet;

/** SQL SECURITY is a relation catalog property from Firebird 4.0. */
public class Firebird40TableReader extends Firebird30TableReader {
	protected Firebird40TableReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected Table createTable(ExResultSet rs) throws SQLException {
		Table table = super.createTable(rs);
		if (rs.getObject("RDB$SQL_SECURITY") != null)
			table.getSpecifics().put("firebird.sqlSecurity", rs.getBoolean("RDB$SQL_SECURITY") ? "DEFINER" : "INVOKER");
		return table;
	}
}
