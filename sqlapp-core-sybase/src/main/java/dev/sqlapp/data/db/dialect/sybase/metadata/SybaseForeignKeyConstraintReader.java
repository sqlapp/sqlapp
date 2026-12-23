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

import java.sql.Connection;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.jdbc.metadata.JdbcForeignKeyConstraintReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.ProductVersionInfo;

/**
 * Sybase foreign key metadata using the same JDBC path as SybaseTableReader.
 * 
 * @author satoh
 * 
 */
public class SybaseForeignKeyConstraintReader extends JdbcForeignKeyConstraintReader {

	public SybaseForeignKeyConstraintReader(Dialect dialect) {
		super(dialect);
	}

	/**
	 * JDBC only exposes imported keys per table; the shared reader reuses table
	 * discovery and maps the driver metadata without vendor SQL resources.
	 */
	@Override
	protected List<ForeignKeyConstraint> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		return super.doGetAll(connection, context, productVersionInfo);
	}

	public static CascadeRule getCascadeRule(boolean isCascade) {
		if (isCascade) {
			return CascadeRule.Cascade;
		}
		return CascadeRule.None;
	}

}
