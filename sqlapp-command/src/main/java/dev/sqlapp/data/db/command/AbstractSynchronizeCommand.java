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

import dev.sqlapp.data.db.command.properties.EqualsHandlerProperty;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.MetadataReader;
import dev.sqlapp.data.db.metadata.MetadataReaderUtils;
import dev.sqlapp.data.db.sql.Options;
import dev.sqlapp.data.db.sql.SqlFactory;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.DbCommonObject;
import dev.sqlapp.data.schemas.DbObject;
import dev.sqlapp.data.schemas.DbObjectCollection;
import dev.sqlapp.data.schemas.DbObjectDifference;
import dev.sqlapp.data.schemas.EqualsHandler;
import dev.sqlapp.data.schemas.ExcludeFilterEqualsHandler;
import dev.sqlapp.data.schemas.SchemaObjectProperties;
import dev.sqlapp.data.schemas.SchemaProperties;
import dev.sqlapp.data.schemas.SchemaUtils;
import dev.sqlapp.data.schemas.properties.CatalogNameProperty;
import dev.sqlapp.data.schemas.properties.SchemaNameProperty;
import dev.sqlapp.util.CommonUtils;
import dev.sqlapp.util.SimpleBeanUtils;

import lombok.Getter;
import lombok.Setter;

/**
 * スキーマ同期コマンド
 * 
 * @author tatsuo satoh
 * 
 */
@Getter
@Setter
public abstract class AbstractSynchronizeCommand extends AbstractFile2DataSourceCommand<DbObjectDifference>
		implements EqualsHandlerProperty {

	private EqualsHandler equalsHandler = new ExcludeFilterEqualsHandler(SchemaProperties.CREATED_AT.getLabel(),
			SchemaProperties.LAST_ALTERED_AT.getLabel(), SchemaObjectProperties.ROWS.getLabel());

	@Override
	protected List<DbObjectDifference> getTarget(final List<DbCommonObject<?>> totalObjects,
			final Connection connection, final Dialect dialect) {
		final EqualsHandler equalsHandler = diffEqualsHandler();
		final List<DbObjectDifference> diffList = CommonUtils.list();
		for (final DbCommonObject<?> object : totalObjects) {
			final MetadataReader<?, ?> reader = MetadataReaderUtils.getMetadataReader(dialect,
					SchemaUtils.getSingularName(object.getClass().getSimpleName()));
			String catalogName = null;
			if (object instanceof CatalogNameProperty) {
				catalogName = ((CatalogNameProperty<?>) object).getCatalogName();
			}
			SimpleBeanUtils.setValueCI(reader, SchemaProperties.CATALOG_NAME.getLabel(), catalogName);
			if (object instanceof DbObject) {
				@SuppressWarnings("rawtypes")
				final DbObjectDifference diff = getDiff((DbObject) object, reader, connection, equalsHandler);
				diffList.add(diff);
			} else {
				@SuppressWarnings("rawtypes")
				final List<DbObjectDifference> ret = getDiff((DbObjectCollection) object, reader, connection,
						equalsHandler);
				diffList.addAll(ret);
			}
		}
		return diffList;

	}

	/**
	 * The equals handler for one run. Called once per run, before any object is
	 * compared.
	 *
	 * @return the handler to compare the objects with
	 */
	protected EqualsHandler diffEqualsHandler() {
		return getEqualsHandler();
	}

	protected List<DbObjectDifference> getDiff(final DbObjectCollection<?> objects, final MetadataReader<?, ?> reader,
			final Connection connection, final EqualsHandler equalsHandler) {
		final List<DbObjectDifference> diffList = CommonUtils.list();
		for (final DbObject<?> obj : objects) {
			final DbObjectDifference diff = getDiff(obj, reader, connection, equalsHandler);
			diffList.add(diff);
		}
		return diffList;
	}

	@SuppressWarnings({ "rawtypes", "unchecked" })
	protected DbObjectDifference getDiff(final DbObject obj, final MetadataReader reader, final Connection connection,
			final EqualsHandler equalsHandler) {
		if (obj instanceof SchemaNameProperty) {
			SimpleBeanUtils.setValue(reader, SchemaProperties.SCHEMA_NAME.getLabel(),
					((SchemaNameProperty) obj).getSchemaName());
		}
		final List<DbObject> originals = reader.getAllFull(connection);
		final DbObjectDifference diff;
		if (originals.isEmpty()) {
			diff = new DbObjectDifference((DbObject<?>) null, (DbObject<?>) obj, equalsHandler);
		} else {
			final DbObject original = CommonUtils.first(originals);
			diff = original.diff(obj, equalsHandler);
		}
		return diff;
	}

	@Override
	protected void handle(final DbObjectDifference diff, final SqlFactoryRegistry sqlFactoryRegistry,
			final Connection connection, final Dialect dialect) throws Exception {
		final SqlFactory<?> sqlFactory = sqlFactoryRegistry.getSqlFactory(diff, SqlType.ALTER);
		final Options sqlOptions = sqlFactory.getOptions().clone();
		sqlFactory.setOptions(sqlOptions);
		final List<SqlOperation> sqlTexts = sqlFactory.createDiffSql(diff);
		getSqlExecutor().execute(sqlTexts);
	}

}
