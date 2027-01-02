/* Copyright (C) 2027 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mdb.metadata;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.jdbc.metadata.JdbcViewReader;
import dev.sqlapp.data.db.dialect.mdb.MdbFileLoader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Table;
import io.github.spannm.jackcess.Database;

/**
 * Reads the saved queries with their SQL from the file. JDBC reports only the names
 * of the queries that UCanAccess could load.
 */
public class MdbViewReader extends JdbcViewReader {

	public MdbViewReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Table> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		try {
			final Database database = MdbMetadataSupport.database(connection);
			if (database == null) {
				return super.doGetAll(connection, context, productVersionInfo);
			}
			final String contextName = getObjectName(context);
			final String requested = contextName == null || contextName.isEmpty() ? getObjectName() : contextName;
			final List<Table> views = new ArrayList<>(MdbFileLoader.views(database));
			views.removeIf(view -> !MdbMetadataSupport.matchesName(requested, view.getName()));
			return views;
		} catch (final SQLException | IOException e) {
			throw new RuntimeException("Failed to read Access saved queries", e);
		}
	}
}
