/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.metadata;

import java.sql.SQLException;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.metadata.MySqlViewReader;
import dev.sqlapp.data.db.dialect.mysql.sql.MySqlCreateViewFactory;
import dev.sqlapp.data.db.dialect.mysql.util.MySqlDefiner;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.ExResultSet;

/**
 * MySQL view reader for OceanBase.
 * <p>
 * OceanBase 4.x does not record {@code SQL SECURITY}: it reports
 * {@code SECURITY_TYPE = 'NONE'} for every view and omits the clause from
 * {@code SHOW CREATE VIEW}. {@code NONE} is not a valid MySQL security type,
 * so it is dropped and the view is recreated with the server default.
 * <p>
 * OceanBase {@code CREATE VIEW} also rejects a {@code DEFINER} clause, so the
 * catalog definer is not kept either. An explicit
 * {@link MySqlDefiner#DEFINER} set by the user is still generated and then
 * rejected by the server.
 */
public class OceanBaseMySqlViewReader extends MySqlViewReader {
	/**
	 * Creates the reader.
	 *
	 * @param dialect OceanBase MySQL-mode dialect
	 */
	protected OceanBaseMySqlViewReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected Table createTable(final ExResultSet rs) throws SQLException {
		final Table view = super.createTable(rs);
		if ("NONE".equalsIgnoreCase(view.getSpecifics().get(MySqlCreateViewFactory.SECURITY_TYPE))) {
			view.getSpecifics().remove(MySqlCreateViewFactory.SECURITY_TYPE);
		}
		view.getSpecifics().remove(MySqlDefiner.RAW_DEFINER);
		return view;
	}
}
