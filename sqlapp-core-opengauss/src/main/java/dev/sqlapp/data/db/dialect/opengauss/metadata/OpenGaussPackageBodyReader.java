/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.PackageBodyReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.PackageBody;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Reads openGauss package bodies from {@code gs_package} as complete
 * {@code CREATE OR REPLACE PACKAGE BODY} statements in {@code definition},
 * including the initialization block. A package without a body yields none.
 */
public class OpenGaussPackageBodyReader extends PackageBodyReader {
	public OpenGaussPackageBodyReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<PackageBody> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<PackageBody> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("packages.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				final String declarations = getString(rs, "body_source");
				if (declarations == null) {
					return;
				}
				final String schema = getString(rs, "schema_name");
				final String name = getString(rs, "package_name");
				final PackageBody object = new PackageBody(name);
				object.setCatalogName(getString(rs, "catalog_name"));
				object.setSchemaName(schema);
				object.setDefinition(OpenGaussPackageSources.body(getDialect(), schema, name, declarations,
						getString(rs, "initialization_source")));
				result.add(object);
			}
		});
		return result;
	}
}
