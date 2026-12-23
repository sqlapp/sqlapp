/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-informix.
 */
package dev.sqlapp.data.db.dialect.informix.metadata;

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.jdbc.metadata.JdbcViewReader;
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/** Reads Informix view definitions from the system catalog. */
public class InformixViewReader extends JdbcViewReader {
	public InformixViewReader(final Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Table> doGetAll(final Connection connection, final ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlNodeCache().getString("views.sql");
		List<Table> result = list();
		Map<Table, StringBuilder> definitions = new LinkedHashMap<>();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(final ExResultSet rs) throws SQLException {
				String name = getString(rs, TABLE_NAME);
				String schemaName = getString(rs, SCHEMA_NAME);
				Table view = result.isEmpty() ? null : result.get(result.size() - 1);
				if (view == null || !name.equals(view.getName()) || !schemaName.equals(view.getSchemaName())) {
					view = createTable(name);
					view.setCatalogName(getString(rs, CATALOG_NAME));
					view.setSchemaName(schemaName);
					result.add(view);
					definitions.put(view, new StringBuilder());
				}
				final String text = rs.getString("view_definition");
				if (text == null)
					throw new IllegalStateException("Missing Informix view text: " + schemaName + "." + name);
				definitions.get(view).append(text);
			}
		});
		definitions.forEach((view, definition) -> {
			if (getReaderOptions().isReadDefinition() || getReaderOptions().isReadStatement()) {
				final String text = definition.toString().stripTrailing();
				if (text.isBlank())
					throw new IllegalStateException("Missing Informix CREATE VIEW text: " + view.getName());
				view.setDefinition(text);
			}
		});
		return result;
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new InformixColumnReader(getDialect());
	}
}
