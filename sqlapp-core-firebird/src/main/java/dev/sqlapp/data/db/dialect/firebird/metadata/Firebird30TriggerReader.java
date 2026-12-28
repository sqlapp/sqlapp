/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.firebird.metadata;

import java.sql.SQLException;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Trigger;
import dev.sqlapp.jdbc.ExResultSet;

/** External trigger engines became available in Firebird 3.0. */
public class Firebird30TriggerReader extends Firebird25TriggerReader {
	protected Firebird30TriggerReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void readVersionProperties(ExResultSet rs, Trigger trigger) throws SQLException {
		super.readVersionProperties(rs, trigger);
		String engine = dev.sqlapp.util.CommonUtils.trim(getString(rs, "RDB$ENGINE_NAME"));
		if (engine != null) {
			trigger.getSpecifics().put("firebird.external.engine", engine);
			trigger.getSpecifics().put("firebird.external.entrypoint",
					dev.sqlapp.util.CommonUtils.trim(getString(rs, "RDB$ENTRYPOINT")));
		}
	}
}
