/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.mysql.model.MySqlModelRebuild;
import dev.sqlapp.data.parameter.ParametersContext;

/** TiDB loss inventory; views survive a rebuild and are checked by the executor. */
final class TiDbModelRebuildCatalog extends MySqlModelRebuild {
	private final Dialect dialect;

	TiDbModelRebuildCatalog(Dialect dialect) { this.dialect = dialect; }

	@Override
	protected void readDependencies(Connection connection, boolean fold) {
		// TiDB has no VIEW_TABLE_USAGE. Do not infer destructive DROP VIEW operations
		// from a possible reference by name. The executor retains and validates views.
	}

	@Override
	protected String tablePrivilegesSource() {
		return "(SELECT Db AS TABLE_SCHEMA,Table_name AS TABLE_NAME,"
				+ "CONCAT(QUOTE(User),'@',QUOTE(Host)) AS GRANTEE,CAST(Table_priv AS CHAR) AS PRIVILEGE_TYPE"
				+ " FROM mysql.tables_priv) AS tidb_table_grants";
	}

	@Override
	protected String columnPrivilegesSource() {
		return "(SELECT Db AS TABLE_SCHEMA,Table_name AS TABLE_NAME,Column_name AS COLUMN_NAME,"
				+ "CONCAT(QUOTE(User),'@',QUOTE(Host)) AS GRANTEE,CAST(Column_priv AS CHAR) AS PRIVILEGE_TYPE"
				+ " FROM mysql.columns_priv) AS tidb_column_grants";
	}

	@Override
	protected void readAdditionalLosses(Connection connection, List<Relation> relations, boolean fold) throws SQLException {
		var reader = dialect.getCatalogReader().getSchemaReader().getTableReader().getCheckConstraintReader();
		var context = new ParametersContext();
		context.put("schemaName", relations.stream().map(Relation::database).distinct().toList());
		context.put("tableName", relations.stream().map(Relation::table).distinct().toList());
		for (var constraint : reader.getAll(connection, context)) {
			if (relations.stream().anyMatch(r -> r.database().equalsIgnoreCase(constraint.getSchemaName())
					&& r.table().equalsIgnoreCase(constraint.getTableName())))
				addLoss(constraint.getSchemaName(), constraint.getTableName(), fold,
						"check constraint " + constraint.getName());
		}
	}
}
