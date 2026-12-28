/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata;

import java.sql.SQLException;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlFunction553Reader;
import dev.sqlapp.data.schemas.Function;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;

/** MySQL function reader with OceanBase routine definers normalized. */
public class OceanBaseMySqlFunctionReader extends MySqlFunction553Reader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect OceanBase MySQL-mode dialect
	 */
	protected OceanBaseMySqlFunctionReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected Function createFunction(final ExResultSet rs, final ProductVersionInfo productVersionInfo)
			throws SQLException {
		final Function routine = super.createFunction(rs, productVersionInfo);
		OceanBaseMySqlDefiner.normalize(routine.getSpecifics());
		return routine;
	}
}
