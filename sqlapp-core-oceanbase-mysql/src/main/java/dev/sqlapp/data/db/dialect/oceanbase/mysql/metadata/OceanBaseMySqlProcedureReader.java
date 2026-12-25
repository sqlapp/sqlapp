/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata;

import java.sql.SQLException;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlProcedure553Reader;
import dev.sqlapp.data.schemas.Procedure;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;

/** MySQL procedure reader with OceanBase routine definers normalized. */
public class OceanBaseMySqlProcedureReader extends MySqlProcedure553Reader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect OceanBase MySQL-mode dialect
	 */
	protected OceanBaseMySqlProcedureReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected Procedure createProcedure(final ExResultSet rs, final ProductVersionInfo productVersionInfo)
			throws SQLException {
		final Procedure routine = super.createProcedure(rs, productVersionInfo);
		OceanBaseMySqlDefiner.normalize(routine.getSpecifics());
		return routine;
	}
}
