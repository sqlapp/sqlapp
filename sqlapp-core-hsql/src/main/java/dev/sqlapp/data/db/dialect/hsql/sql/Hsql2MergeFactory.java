/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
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

package dev.sqlapp.data.db.dialect.hsql.sql;

import dev.sqlapp.data.db.dialect.hsql.util.HsqlSqlBuilder;
import dev.sqlapp.data.db.sql.AbstractMergeFactory;
import dev.sqlapp.data.schemas.Column;

/**
 * HSQLDB 2.x MERGE of one row. HSQLDB rejects unquoted identifiers that begin
 * with an underscore, so the target and source aliases have none.
 */
public class Hsql2MergeFactory extends AbstractMergeFactory<HsqlSqlBuilder> {
	@Override
	protected String getSourceValueType(final Column column) {
		if (column.getDataType() != null && column.getDataType().isBinary() && column.getArrayDimension() == 0) {
			// Untyped VALUES parameters default to VARCHAR. A wide varying source
			// preserves bytes without padding or silently truncating to the target size.
			return createSqlBuilder().typeDefinition(dev.sqlapp.data.db.datatype.DataType.VARBINARY,
					null, Integer.MAX_VALUE, null).toString();
		}
		return super.getSourceValueType(column);
	}
}
