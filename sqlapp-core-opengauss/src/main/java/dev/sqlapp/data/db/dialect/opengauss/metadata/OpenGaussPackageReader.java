/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.opengauss.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.PackageReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Package;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Reads openGauss package specifications from {@code gs_package} as complete
 * {@code CREATE OR REPLACE PACKAGE} statements in {@code definition}. Packages
 * exist in Oracle-compatible ({@code A}) databases; the routines that belong to
 * them are not read as functions or procedures.
 */
public class OpenGaussPackageReader extends PackageReader {
	public OpenGaussPackageReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Package> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		final List<Package> result = new ArrayList<>();
		execute(connection, getSqlNodeCache().getString("packages.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				final String schema = getString(rs, "schema_name");
				final String name = getString(rs, "package_name");
				final Package object = new Package(name);
				object.setCatalogName(getString(rs, "catalog_name"));
				object.setSchemaName(schema);
				object.setDefinition(OpenGaussPackageSources.specification(getDialect(), schema, name,
						rs.getBoolean("definer"), getString(rs, "specification_source")));
				result.add(object);
			}
		});
		return result;
	}
}
