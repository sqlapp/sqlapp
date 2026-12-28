/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-sybase.
 *
 * sqlapp-core-sybase is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-sybase is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-sybase.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.sybase.metadata;

import static dev.sqlapp.util.CommonUtils.list;
import static dev.sqlapp.util.CommonUtils.tripleKeyMap;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.metadata.ColumnPair;
import dev.sqlapp.data.db.metadata.ForeignKeyConstraintReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Deferrability;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.util.FlexList;
import dev.sqlapp.util.TripleKeyMap;

/**
 * Foreign keys of SAP ASE from {@code sysreferences}, one query for every table
 * that the context selects: the columns of a key are {@code fokey1} to
 * {@code fokey16} of the table and {@code refkey1} to {@code refkey16} of the
 * referenced table, in key order. ASE declares foreign keys without an update or
 * delete action, which are read as {@link CascadeRule#Restrict}, as the driver
 * metadata reports them, and they are not deferrable.
 * <p>
 * The JDBC metadata of jTDS ({@code sp_fkeys}) is not used: it loses the name of
 * every key, needs one call for each table, and ASE refuses it in a transaction,
 * where an apply of row purge reads its tables. A key from a table of another
 * database is read with that database; a key to a table of another database
 * names it as the referenced catalog, without its owner.
 * </p>
 */
public class SybaseForeignKeyConstraintReader extends ForeignKeyConstraintReader {

	public SybaseForeignKeyConstraintReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<ForeignKeyConstraint> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<ForeignKeyConstraint> list = list();
		final TripleKeyMap<String, String, String, ForeignKeyConstraint> constraints = tripleKeyMap();
		final TripleKeyMap<String, String, String, FlexList<ColumnPair>> columns = tripleKeyMap();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String catalogName = getString(rs, CATALOG_NAME);
				String schemaName = getString(rs, SCHEMA_NAME);
				String name = getString(rs, CONSTRAINT_NAME);
				FlexList<ColumnPair> pairs = columns.get(catalogName, schemaName, name);
				if (constraints.get(catalogName, schemaName, name) == null) {
					ForeignKeyConstraint constraint = createForeignKeyConstraint(rs);
					pairs = new FlexList<>();
					constraints.put(catalogName, schemaName, name, constraint);
					columns.put(catalogName, schemaName, name, pairs);
					list.add(constraint);
				}
				ColumnPair pair = new ColumnPair();
				pair.refCatalogName = getString(rs, "ref_catalog_name");
				pair.refSchemaName = getString(rs, "ref_schema_name");
				pair.refTableName = getString(rs, "ref_table_name");
				pair.refColumnName = getString(rs, "ref_column_name");
				pair.columnName = getString(rs, COLUMN_NAME);
				pairs.add(pair);
			}
		});
		setForeignKeyConstraintColumns(columns, list);
		return list;
	}

	protected ForeignKeyConstraint createForeignKeyConstraint(ExResultSet rs) throws SQLException {
		ForeignKeyConstraint constraint = new ForeignKeyConstraint(getString(rs, CONSTRAINT_NAME));
		constraint.setCatalogName(getString(rs, CATALOG_NAME));
		constraint.setSchemaName(getString(rs, SCHEMA_NAME));
		constraint.setTableName(getString(rs, TABLE_NAME));
		constraint.setUpdateRule(CascadeRule.parse(DatabaseMetaData.importedKeyRestrict));
		constraint.setDeleteRule(CascadeRule.parse(DatabaseMetaData.importedKeyRestrict));
		constraint.setDeferrability(Deferrability.parse(DatabaseMetaData.importedKeyNotDeferrable));
		return constraint;
	}

	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache().getString("aseForeignKeyConstraints.sql");
	}

	public static CascadeRule getCascadeRule(boolean isCascade) {
		if (isCascade) {
			return CascadeRule.Cascade;
		}
		return CascadeRule.None;
	}

}
