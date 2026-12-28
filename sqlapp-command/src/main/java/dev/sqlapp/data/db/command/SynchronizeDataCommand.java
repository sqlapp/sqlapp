/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-command.
 *
 * sqlapp-command is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-command is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-command.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.command;

import java.sql.Connection;
import java.util.List;

import dev.sqlapp.data.db.command.properties.SqlTypeProperty;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.MetadataReader;
import dev.sqlapp.data.db.metadata.MetadataReaderUtils;
import dev.sqlapp.data.db.sql.SqlFactory;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.ExcludeFilterEqualsHandler;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.SchemaProperties;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.properties.CatalogNameProperty;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.SimpleBeanUtils;

import lombok.Getter;
import lombok.Setter;

/**
 * データ同期コマンド
 * 
 * @author tatsuo satoh
 * 
 */
@Getter
@Setter
public class SynchronizeDataCommand extends AbstractSynchronizeCommand implements SqlTypeProperty {

	private SqlType sqlType = SqlType.MERGE;

	public SynchronizeDataCommand() {
		this.setEqualsHandler(new ExcludeFilterEqualsHandler(SchemaProperties.CREATED_AT.getLabel(),
				SchemaProperties.LAST_ALTERED_AT.getLabel()));
	}

	/*
	 * (non-Javadoc)
	 * 
	 * @see dev.sqlapp.data.db.command.AbstractFile2DataSourceCommand#handle(java
	 * .util.List, java.sql.Connection)
	 */
	@Override
	protected void handle(final List<DbCommonObject<?>> totalObjects, final Connection connection,
			final Dialect dialect) throws Exception {
		final SqlFactoryRegistry sqlFactoryRegistry = this.getSqlFactoryRegistry(dialect);
		for (final DbCommonObject<?> object : totalObjects) {
			final MetadataReader<?, ?> reader = MetadataReaderUtils.getMetadataReader(dialect,
					SchemaUtils.getSingularName(object.getClass().getSimpleName()));
			String catalogName = null;
			if (object instanceof CatalogNameProperty) {
				catalogName = ((CatalogNameProperty<?>) object).getCatalogName();
			}
			SimpleBeanUtils.setValueCI(reader, SchemaProperties.CATALOG_NAME.getLabel(), catalogName);
			if (object instanceof Schema) {
				handle((Schema) object, connection, sqlFactoryRegistry);
			}
			if (object instanceof Catalog) {
				handle((Catalog) object, connection, sqlFactoryRegistry);
			}
			if (Table.class.equals(object.getClass())) {
				handle((Table) object, connection, sqlFactoryRegistry);
			}
		}
	}

	protected void handle(final Catalog obj, final Connection connection, final SqlFactoryRegistry sqlFactoryRegistry)
			throws Exception {
		List<Table> tables = CommonUtils.list();
		for (final Schema schema : obj.getSchemas()) {
			tables.addAll(schema.getTables());
		}
		tables = SchemaUtils.getNewSortedTableList(tables, Table.TableOrder.CREATE);
		for (final Table table : tables) {
			handle(table, connection, sqlFactoryRegistry);
		}
	}

	protected void handle(final Schema obj, final Connection connection, final SqlFactoryRegistry sqlFactoryRegistry)
			throws Exception {
		final List<Table> tables = SchemaUtils.getNewSortedTableList(obj.getTables(), Table.TableOrder.CREATE);
		for (final Table table : tables) {
			handle(table, connection, sqlFactoryRegistry);
		}
	}

	protected void handle(final Table obj, final Connection connection, final SqlFactoryRegistry sqlFactoryRegistry)
			throws Exception {
		final SqlFactory<Table> sqlFactory = sqlFactoryRegistry.getSqlFactory(obj, sqlType);
		final List<SqlOperation> sqls = sqlFactory.createSql(obj);
		this.getSqlExecutor().execute(sqls);
	}

}
