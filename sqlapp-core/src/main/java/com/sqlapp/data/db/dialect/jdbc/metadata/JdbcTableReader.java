/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package com.sqlapp.data.db.dialect.jdbc.metadata;

import static com.sqlapp.util.CommonUtils.emptyToNull;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.CheckConstraintReader;
import com.sqlapp.data.db.metadata.ColumnReader;
import com.sqlapp.data.db.metadata.ExcludeConstraintReader;
import com.sqlapp.data.db.metadata.ForeignKeyConstraintReader;
import com.sqlapp.data.db.metadata.IndexReader;
import com.sqlapp.data.db.metadata.TableReader;
import com.sqlapp.data.db.metadata.UniqueConstraintReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.data.schemas.Table;
import com.sqlapp.util.CommonUtils;

/**
 * 汎用のテーブル読み込みクラス
 * 
 * @author satoh
 * 
 */
public class JdbcTableReader extends TableReader {

	public JdbcTableReader(Dialect dialect) {
		super(dialect);
	}

	/**
	 * テーブルタイプ "TABLE","VIEW", "SYSTEM TABLE", "GLOBAL TEMPORARY", "LOCAL
	 * TEMPORARY", "ALIAS", "SYNONYM".
	 */
	private String[] tableTypes = new String[] { "TABLE", "SYSTEM TABLE" };

	@Override
	protected List<Table> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		try {
			Set<String> schemaFilter = toStringSet(context == null ? null : context.get(SCHEMA_NAME));
			Set<String> tableFilter = toStringSet(context == null ? null : context.get(getNameLabel()));
			String schemaPattern = schemaFilter.size() == 1 ? schemaFilter.iterator().next()
					: (schemaFilter.isEmpty() ? emptyToNull(this.getSchemaName()) : null);
			String tablePattern = tableFilter.size() == 1 ? tableFilter.iterator().next()
					: (tableFilter.isEmpty() ? emptyToNull(this.getObjectName()) : null);
			List<Table> result = JdbcMetadataUtils.getMetadata(connection,
					CommonUtils.coalesce(emptyToNull(this.getCatalogName(context)), emptyToNull(this.getCatalogName())),
					schemaPattern, tablePattern, getTableType());
			if (schemaFilter.size() > 1 || tableFilter.size() > 1) {
				result.removeIf(t -> (schemaFilter.size() > 1 && !schemaFilter.contains(t.getSchemaName()))
						|| (tableFilter.size() > 1 && !tableFilter.contains(t.getName())));
			}
			return result;
		} catch (SQLException e) {
			throw new RuntimeException(e);
		}
	}

	private static Set<String> toStringSet(Object value) {
		Set<String> result = new java.util.LinkedHashSet<>();
		if (value == null) {
			return result;
		}
		if (value instanceof String s) {
			if (!CommonUtils.isEmpty(s)) {
				result.add(s);
			}
		} else if (value instanceof Iterable<?> iterable) {
			for (Object item : iterable) {
				if (item != null && !CommonUtils.isEmpty(item.toString())) {
					result.add(item.toString());
				}
			}
		} else if (value.getClass().isArray()) {
			int len = java.lang.reflect.Array.getLength(value);
			for (int i = 0; i < len; i++) {
				Object item = java.lang.reflect.Array.get(value, i);
				if (item != null && !CommonUtils.isEmpty(item.toString())) {
					result.add(item.toString());
				}
			}
		} else if (!CommonUtils.isEmpty(value.toString())) {
			result.add(value.toString());
		}
		return result;
	}

	@Override
	protected void setFilter(List<Table> tableList, ParametersContext context) {
		context.put(JdbcMetadataUtils.SELECTED_TABLES, List.copyOf(tableList));
		Set<String> catalogNames = CommonUtils.treeSet();
		Set<String> schemaNames = CommonUtils.treeSet();
		Set<String> tableNames = CommonUtils.treeSet();
		for (Table table : tableList) {
			if (table.getCatalogName() != null) {
				catalogNames.add(table.getCatalogName());
			}
			if (table.getSchemaName() != null) {
				schemaNames.add(table.getSchemaName());
			}
			if (table.getName() != null) {
				tableNames.add(table.getName());
			}
		}
		if (catalogNames.size() == 1) {
			context.put("catalogName", catalogNames);
		}
		if (schemaNames.size() == 1) {
			context.put("schemaName", schemaNames);
		}
		if (tableNames.size() == 1) {
			context.put("tableName", tableNames);
		}
	}

	protected String[] getTableType() {
		return tableTypes;
	}

	@Override
	protected ColumnReader newColumnReader() {
		return new JdbcColumnReader(this.getDialect());
	}

	@Override
	protected IndexReader newIndexReader() {
		return new JdbcIndexReader(this.getDialect());
	}

	@Override
	protected UniqueConstraintReader newUniqueConstraintReader() {
		return new JdbcPrimaryKeyConstraintReader(this.getDialect());
	}

	@Override
	protected CheckConstraintReader newCheckConstraintReader() {
		return null;
	}

	@Override
	protected ForeignKeyConstraintReader newForeignKeyConstraintReader() {
		return new JdbcForeignKeyConstraintReader(this.getDialect());
	}

	@Override
	protected ExcludeConstraintReader newExcludeConstraintReader() {
		return null;
	}
}