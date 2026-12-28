/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.metadata;

import java.sql.*;
import java.util.*;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.metadata.PostgresViewReader;
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.*;

public class CockroachViewReader extends PostgresViewReader {
	public CockroachViewReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Table> doGetAll(Connection c, ParametersContext context, ProductVersionInfo version) {
		var result = new ArrayList<Table>();
		try {
			var definitions = CockroachMetadata.definitions(c, "VIEW", context);
			try (var sql = c.createStatement(); var rows = sql.executeQuery("""
					SELECT n.nspname, c.relname
					FROM pg_catalog.pg_class c
					JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
					WHERE c.relkind = 'v'
					ORDER BY n.nspname, c.relname
					""")) {
				while (rows.next()) {
					String schema = rows.getString(1), name = rows.getString(2);
					if (!CockroachMetadata.userSchema(schema)
							|| !CockroachMetadata.matches(context, "schemaName", schema)
							|| !CockroachMetadata.matches(context, "viewName", name))
						continue;
					var object = new View(name).setSchemaName(schema);
					object.setDefinition(CockroachMetadata.definition(definitions, schema, name));
					result.add(object);
				}
			}
		} catch (SQLException e) {
			throw new IllegalStateException("Cannot read CockroachDB View metadata", e);
		}
		return result;
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new CockroachColumnReader(getDialect());
	}
}
