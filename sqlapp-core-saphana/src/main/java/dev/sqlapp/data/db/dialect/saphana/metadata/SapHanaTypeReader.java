/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.TypeReader;
import dev.sqlapp.data.db.metadata.TypeColumnReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Type;
import dev.sqlapp.data.schemas.TypeColumn;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/** HANA stores user-defined table types in TABLES/TABLE_COLUMNS. */
public class SapHanaTypeReader extends TypeReader {
	protected SapHanaTypeReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Type> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo version) {
		final Map<List<String>, Type> types = new LinkedHashMap<>();
		execute(connection, getSqlNodeCache().getString("types.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				final String schema = getString(rs, SCHEMA_NAME);
				final String name = getString(rs, TYPE_NAME);
				final Type type = types.computeIfAbsent(List.of(schema, name),
						ignored -> new Type(name).setSchemaName(schema));
				type.setDialect(getDialect());
				if (rs.getString("TABLE_COLUMN_NAME") != null) {
					final var column = SapHanaRoutineArguments.readColumn(getDialect(), rs);
					type.getColumns()
							.add(new TypeColumn(column.getName()).setDataType(column.getDataType())
									.setDataTypeName(column.getDataTypeName()).setLength(column.getLength())
									.setScale(column.getScale()).setNullable(!column.isNotNull()));
				}
			}
		});
		return new ArrayList<>(types.values());
	}

	@Override
	protected TypeColumnReader newColumnFactory() {
		return null;
	}
}
