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

package dev.sqlapp.data.db.metadata;

import static dev.sqlapp.util.CommonUtils.isEmpty;

import java.sql.Connection;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.AbstractSchemaObject;
import dev.sqlapp.data.schemas.DbObjects;
import dev.sqlapp.data.schemas.MaterializedViewLog;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.SchemaObjectProperties;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.TripleKeyMap;

/**
 * マテビューログ読み込み
 * 
 * @author satoh
 *
 */
public abstract class MaterializedViewLogReader extends AbstractSchemaObjectReader<MaterializedViewLog> {

	protected MaterializedViewLogReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected SchemaObjectProperties getSchemaObjectProperties() {
		return SchemaObjectProperties.MATERIALIZED_VIEW_LOGS;
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see
	 * dev.sqlapp.data.db.dialect.metadata.AbstractNamedMetadataFactory#getNameLabel
	 * ()
	 */
	@Override
	protected String getNameLabel() {
		return DbObjects.MATERIALIZED_VIEW_LOG.getCamelCaseNameLabel();
	}

	protected <T extends AbstractSchemaObject<? super T>> TripleKeyMap<String, String, String, List<T>> getTableObjectKeyMap(
			Connection connection, TableObjectReader<T> reader) {
		if (reader == null) {
			return new TripleKeyMap<String, String, String, List<T>>();
		}
		List<T> ccList = reader.getAllFull(connection);
		TripleKeyMap<String, String, String, List<T>> ccMap = reader.toKeyMap(ccList);
		return ccMap;
	}

	@Override
	public List<MaterializedViewLog> getAllFull(Connection connection) {
		ParametersContext context = defaultParametersContext(connection);
		List<MaterializedViewLog> tableList = getAll(connection, context);
		loadAllMetadata(connection, tableList);
		return tableList;
	}

	protected void loadAllMetadata(Connection connection, List<MaterializedViewLog> materializedViewLogList) {
		TripleKeyMap<String, String, String, List<ReferenceColumn>> columnMap = getTableObjectKeyMap(connection,
				getMaterializedViewLogColumnReader());
		for (MaterializedViewLog materializedViewLog : materializedViewLogList) {
			materializedViewLog.setDialect(this.getDialect());
			List<ReferenceColumn> columns = columnMap.get(materializedViewLog.getCatalogName(), materializedViewLog.getSchemaName(),
					materializedViewLog.getMasterTableName());
			if (!isEmpty(columns)) {
				materializedViewLog.getColumns().addAll(columns);
				columnMap.remove(materializedViewLog.getCatalogName(), materializedViewLog.getSchemaName(), materializedViewLog.getMasterTableName());
			}
		}
	}

	protected TripleKeyMap<String, String, String, List<ReferenceColumn>> getTableObjectKeyMap(Connection connection,
			MaterializedViewLogColumnReader reader) {
		if (reader == null) {
			return new TripleKeyMap<String, String, String, List<ReferenceColumn>>();
		}
		List<ReferenceColumn> ccList = reader.getAllFull(connection);
		TripleKeyMap<String, String, String, List<ReferenceColumn>> ccMap = reader.toKeyMap(ccList);
		return ccMap;
	}

	protected void setTableObjects(Connection connection, TableObjectReader<?> reader, Table table) {
		if (reader != null) {
			reader.loadFull(connection, table);
		}
	}

	protected MaterializedViewLogColumnReader getMaterializedViewLogColumnReader() {
		MaterializedViewLogColumnReader reader = newMaterializedViewLogColumnReader();
		setObjectName(reader);
		return reader;
	}

	protected abstract MaterializedViewLogColumnReader newMaterializedViewLogColumnReader();

	protected void setObjectName(MaterializedViewLogColumnReader reader) {
		if (reader != null) {
			reader.setCatalogName(this.getCatalogName());
			reader.setSchemaName(this.getSchemaName());
			reader.setObjectName(this.getObjectName());
			initializeChild(reader);
		}
	}
}
