/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.metadata;

import java.sql.SQLException;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Trigger;
import dev.sqlapp.jdbc.ExResultSet;

/** Preserves explicit SQL SECURITY while leaving inherited security unset. */
public class Firebird40TriggerReader extends Firebird30TriggerReader {
	protected Firebird40TriggerReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void readVersionProperties(ExResultSet rs, Trigger trigger) throws SQLException {
		super.readVersionProperties(rs, trigger);
		if (rs.getObject("RDB$SQL_SECURITY") != null)
			trigger.getSpecifics().put("firebird.sqlSecurity",
					rs.getBoolean("RDB$SQL_SECURITY") ? "DEFINER" : "INVOKER");
	}
}
