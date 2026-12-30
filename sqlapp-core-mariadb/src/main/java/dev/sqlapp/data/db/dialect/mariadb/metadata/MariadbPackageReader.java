/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.metadata;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.PackageReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Package;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.sql.SqlParser;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.ExResultSet;

/** Two set-based reads (charset inventory and selected mysql.proc rows), no SHOW per object. */
public class MariadbPackageReader extends PackageReader {
	public MariadbPackageReader(Dialect dialect) { super(dialect); }
	@Override protected List<Package> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		List<Package> result = new ArrayList<>();
		String sql = MariadbPackageSources.query(connection, "PACKAGE", getReaderOptions().isReadStatement());
		execute(connection, SqlParser.getInstance().parse(getDialect(), sql), context, new ResultSetNextHandler() {
			@Override public void handleResultSetNext(ExResultSet rows) throws java.sql.SQLException {
				Package object = new Package(rows.getString("name"));
				MariadbPackageSources.read(rows, object, "PACKAGE", getReaderOptions().isReadStatement());
				result.add(object);
			}
		});
		return result;
	}
}
