/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.metadata;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.PackageBodyReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.PackageBody;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.sql.SqlParser;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.ExResultSet;

/** Two set-based reads (charset inventory and selected mysql.proc rows), no SHOW per object. */
public class MariadbPackageBodyReader extends PackageBodyReader {
	public MariadbPackageBodyReader(Dialect dialect) { super(dialect); }
	@Override protected List<PackageBody> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		List<PackageBody> result = new ArrayList<>();
		String sql = MariadbPackageSources.query(connection, "PACKAGE BODY", getReaderOptions().isReadStatement());
		execute(connection, SqlParser.getInstance().parse(getDialect(), sql), context, new ResultSetNextHandler() {
			@Override public void handleResultSetNext(ExResultSet rows) throws java.sql.SQLException {
				PackageBody object = new PackageBody(rows.getString("name"));
				MariadbPackageSources.read(rows, object, "PACKAGE BODY", getReaderOptions().isReadStatement());
				result.add(object);
			}
		});
		return result;
	}
}
