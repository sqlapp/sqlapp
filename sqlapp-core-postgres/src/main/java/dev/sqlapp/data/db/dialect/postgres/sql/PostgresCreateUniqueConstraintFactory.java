/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-postgres.
 *
 * sqlapp-core-postgres is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-postgres is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-postgres.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.postgres.sql;

import java.util.List;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.UniqueConstraint;

import dev.sqlapp.data.db.dialect.postgres.util.PostgresSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateUniqueConstraintFactory;

/**
 * Unique Constraint生成クラス
 * 
 * @author satoh
 * 
 */
public class PostgresCreateUniqueConstraintFactory extends AbstractCreateUniqueConstraintFactory<PostgresSqlBuilder> {

	@Override
	protected void addDeferrability(UniqueConstraint constraint, PostgresSqlBuilder builder) {
		PostgresConstraintOptions.appendFillFactor(constraint, builder);
	}

	@Override
	public List<SqlOperation> createSql(UniqueConstraint constraint) {
		List<SqlOperation> result = super.createSql(constraint);
		if (!result.isEmpty() && constraint.getRemarks() != null) {
			var builder = createSqlBuilder();
			PostgresConstraintOptions.constraintComment(constraint, constraint.getTable(), builder,
					getOptions().isDecorateSchemaName());
			addSql(result, builder, SqlType.SET_COMMENT, constraint);
		}
		if (!result.isEmpty() && PostgresConstraintOptions.backingIndexRemarks(constraint) != null) {
			var builder = createSqlBuilder();
			PostgresConstraintOptions.backingIndexComment(constraint, builder, getOptions().isDecorateSchemaName());
			addSql(result, builder, SqlType.SET_COMMENT, constraint.getIndex());
		}
		return result;
	}
}
