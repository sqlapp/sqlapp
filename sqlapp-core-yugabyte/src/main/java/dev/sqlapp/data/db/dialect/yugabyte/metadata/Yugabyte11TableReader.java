/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.yugabyte.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.Postgres110TableReader;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.parameter.ParametersContext;

public class Yugabyte11TableReader extends Postgres110TableReader {
	public Yugabyte11TableReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected void setMetadataDetail(Connection connection, ParametersContext context, List<Table> tables)
			throws SQLException {
		super.setMetadataDetail(connection, context, tables);
		YugabytePlacementReader.readAll(connection, tables);
	}
}
