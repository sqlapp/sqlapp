/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core-oracle.
 *
 * sqlapp-core-oracle is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-oracle is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-oracle.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.data.db.dialect.oracle.sql;

import dev.sqlapp.data.db.dialect.oracle.util.OracleSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractCreateDimensionFactory;
import dev.sqlapp.data.schemas.Dimension;
import dev.sqlapp.data.schemas.DimensionLevel;
import dev.sqlapp.data.schemas.DimensionLevelColumn;

public class OracleCreateDimensionFactory extends AbstractCreateDimensionFactory<OracleSqlBuilder> {

	@Override
	protected void addCreateObject(final Dimension obj, OracleSqlBuilder builder) {
		builder.create().space();
		builder._add(obj.getClass().getSimpleName().toUpperCase());
		builder.name(obj, this.getOptions().isDecorateSchemaName());
		builder.appendIndent(+1);
		for (DimensionLevel level : obj.getLevels()) {
			builder.lineBreak();
			builder.level().space().name(level).space().is().space()._add("(");
			boolean first = true;
			for (DimensionLevelColumn column : level.getColumns()) {
				if (!first) {
					builder._add(", ");
				}
				builder._add(column.getName());
			}
			builder._add(")");
		}
		builder.appendIndent(-1);
	}
}
