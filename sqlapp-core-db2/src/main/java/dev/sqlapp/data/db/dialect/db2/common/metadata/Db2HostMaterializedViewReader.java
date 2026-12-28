/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.common.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.db2.util.Db2CreationContext;
import dev.sqlapp.data.db.metadata.ColumnReader;
import dev.sqlapp.data.db.metadata.ExcludeConstraintReader;
import dev.sqlapp.data.db.metadata.IndexReader;
import dev.sqlapp.data.db.metadata.MaterializedViewReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.MaterializedView;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;

/**
 * Materialized query tables. As in the LUW dialect the MQT is recreated from a
 * complete CREATE TABLE in {@code definition}: z/OS stores that statement in
 * SYSVIEWS.STATEMENT; IBM i stores only the query, so the statement is built
 * from the query, the catalog options and the loaded column names.
 */
class Db2HostMaterializedViewReader extends MaterializedViewReader {
	/** Transient marker for an IBM i MQT whose definition needs its columns. */
	private static final String PENDING_QUERY = "DB2_HOST_TMP_MQT_QUERY";
	private final Class<?> resources;

	Db2HostMaterializedViewReader(Dialect dialect, Class<?> resources) {
		super(dialect);
		this.resources = resources;
	}

	@Override
	protected List<Table> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		List<Table> result = new ArrayList<>();
		execute(connection, getSqlNodeCache(resources).getString("materializedViews.sql"), context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				var materializedView = new MaterializedView(id(rs, "TABLE_NAME"));
				materializedView.setSchemaName(id(rs, "SCHEMA_NAME"));
				materializedView.setRemarks(rs.getString("REMARKS"));
				String text = rs.getString("MQT_TEXT");
				if (text == null || text.isBlank() || text.indexOf('\0') >= 0)
					throw new SQLException("Missing or truncated MQT definition: " + materializedView.getName());
				String refresh = id(rs, "REFRESH"), maintenance = id(rs, "MAINTENANCE"), enable = id(rs, "ENABLE_FLAG");
				materializedView.getSpecifics().put("REFRESH", refresh);
				materializedView.getSpecifics().put("QUALIFIER", materializedView.getSchemaName());
				if ("D".equals(id(rs, "TEXT_KIND"))) {
					if (!text.stripLeading().matches("(?is)CREATE\\s+TABLE\\b.*"))
						throw new SQLException("MQT catalog text is not a complete CREATE TABLE: " + materializedView.getName());
					materializedView.setDefinition(text.strip());
					String path = rs.getString("SQL_PATH");
					if (path != null && !path.isBlank())
						materializedView.getSpecifics().put("FUNC_PATH", path);
				} else {
					// IBM i: only REFRESH DEFERRED and MAINTAINED BY USER exist.
					if (!"DEFERRED".equals(refresh) || !"USER".equals(maintenance)
							|| (!"YES".equals(enable) && !"NO".equals(enable)))
						throw new SQLException("Unsupported MQT options " + refresh + "/" + maintenance + "/" + enable
								+ ": " + materializedView.getName());
					materializedView.getSpecifics().put("MAINTENANCE", maintenance);
					materializedView.getSpecifics().put("ENABLE", enable);
					String isolation = id(rs, "ISOLATION");
					if (isolation != null && !isolation.isBlank())
						materializedView.getSpecifics().put("DB2_HOST_MQT_ISOLATION", isolation);
					materializedView.getSpecifics().put(PENDING_QUERY, text.strip());
				}
				result.add(materializedView);
			}
		});
		return result;
	}

	@Override
	protected void setMetadataDetail(Connection connection, ParametersContext context, List<Table> tableList)
			throws java.sql.SQLException {
		super.setMetadataDetail(connection, context, tableList);
		for (Table table : tableList) {
			String query = table.getSpecifics().get(PENDING_QUERY);
			if (query == null)
				continue;
			if (table.getColumns().isEmpty())
				throw new IllegalArgumentException("MQT columns not found: " + table.getName());
			var sql = new StringBuilder("CREATE TABLE ")
					.append(Db2CreationContext.qualified(table.getSchemaName(), table.getName())).append(" (");
			int count = 0;
			for (Column column : table.getColumns())
				sql.append(count++ > 0 ? ", " : "").append(Db2CreationContext.identifier(column.getName()));
			sql.append(") AS (").append(query).append(") DATA INITIALLY DEFERRED REFRESH DEFERRED ")
					.append("YES".equals(table.getSpecifics().get("ENABLE")) ? "ENABLE" : "DISABLE")
					.append(" QUERY OPTIMIZATION MAINTAINED BY USER");
			table.setDefinition(sql.toString());
			Db2HostSecurityReaders.removeSpecific(table, PENDING_QUERY);
		}
	}

	@Override
	protected ColumnReader newColumnReader() {
		return getDialect().getCatalogReader().getSchemaReader().getTableReader().getColumnReader();
	}

	@Override
	protected IndexReader newIndexReader() {
		return new Db2HostSupplementalReaders.Indexes(getDialect(), resources);
	}

	@Override
	protected ExcludeConstraintReader newExcludeConstraintReader() {
		return null;
	}

	private static String id(ExResultSet rs, String name) throws SQLException {
		String value = rs.getString(name);
		return value == null ? null : value.stripTrailing();
	}
}
