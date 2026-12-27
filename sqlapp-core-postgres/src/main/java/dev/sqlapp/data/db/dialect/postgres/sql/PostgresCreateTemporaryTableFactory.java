/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-hsql.
 *
 * sqlapp-core-hsql is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hsql is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hsql.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.postgres.sql;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateTemporaryTableFactory;
import dev.sqlapp.data.schemas.Table;

/**
 * CREATE TEMPORARY TABLE
 * 
 * @author satoh
 * 
 */
public class PostgresCreateTemporaryTableFactory extends AbstractCreateTemporaryTableFactory<PostgresSqlBuilder> {
	@Override
	protected void validateTableDefinition(Table table) {
		super.validateTableDefinition(table);
		for (var constraint : table.getConstraints().getNotNullConstraints())
			if (Boolean.FALSE.equals(constraint.getValidated()) || constraint.isNoInherit())
				throw new UnsupportedOperationException(
						"Temporary table generation cannot retain named NOT NULL lifecycle options: " + constraint.getName());
	}

	@Override
	protected void addCreateObject(final Table obj, final PostgresSqlBuilder builder) {
		String prefix = this.getTableOptions().getTemporaryTableNamePrefix().apply(obj);
		String suffix = this.getTableOptions().getTemporaryTableNameSuffix().apply(obj);
		builder.create().temporary().table();
		builder.space()._add(
				this.getDialect().getTemporaryTableName(obj, prefix, suffix, this.getOptions().isDecorateSchemaName()));
	}

}
