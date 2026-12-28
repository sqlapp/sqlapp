/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.yugabyte.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres130TableReader;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.parameter.ParametersContext;

public class Yugabyte15TableReader extends Postgres130TableReader {
	public Yugabyte15TableReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void setMetadataDetail(Connection connection, ParametersContext context, List<Table> tables)
			throws SQLException {
		super.setMetadataDetail(connection, context, tables);
		YugabytePlacementReader.readAll(connection, tables);
	}
}
