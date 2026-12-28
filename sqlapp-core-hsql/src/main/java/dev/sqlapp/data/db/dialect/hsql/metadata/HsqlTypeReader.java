/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.hsql.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.TypeReader;
import dev.sqlapp.data.db.metadata.TypeColumnReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/** HSQLDB 2.x distinct scalar types; source type SQL remains opaque. */
public class HsqlTypeReader extends TypeReader {
	protected HsqlTypeReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Type> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		List<Type> result = new ArrayList<>();
		if (version.getMajorVersion() < 2)
			return result;
		execute(connection, getSqlNodeCache().getString("types.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				var type = new Type(getString(rs, "USER_DEFINED_TYPE_NAME"));
				type.setCatalogName(getString(rs, "USER_DEFINED_TYPE_CATALOG"));
				type.setSchemaName(getString(rs, "USER_DEFINED_TYPE_SCHEMA"));
				String source = getString(rs, "SOURCE_DTD_IDENTIFIER");
				if (source == null || source.isBlank()) {
					throw new IllegalArgumentException(
							"HSQLDB distinct type has no source definition: " + type.getName());
				}
				if (getReaderOptions().isReadStatement())
					type.setStatement(source);
				if (getReaderOptions().isReadDefinition()) {
					var sql = getDialect().createSqlBuilder().create().type().name(type, true).as().space()
							._add(source);
					type.setDefinition(sql.toString());
				}
				result.add(type);
			}
		});
		return result;
	}

	@Override
	protected TypeColumnReader newColumnFactory() {
		return null;
	}
}
