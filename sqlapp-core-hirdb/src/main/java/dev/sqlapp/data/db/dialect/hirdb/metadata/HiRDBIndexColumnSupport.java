/*
 * Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com>
 *
 * This file is part of sqlapp-core-hirdb.
 *
 * sqlapp-core-hirdb is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core-hirdb is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core-hirdb.  If not, see <http://www.gnu.org/licenses/>.
 */
package dev.sqlapp.data.db.dialect.hirdb.metadata;

import java.sql.SQLException;
import dev.sqlapp.data.schemas.ReferenceColumnCollection;
import dev.sqlapp.jdbc.ExResultSet;

/**
 * Rejects incomplete or ambiguous index keys before exposing a schema model.
 */
final class HiRDBIndexColumnSupport {
	private HiRDBIndexColumnSupport() {
	}

	/** FREE_AREA is the PCTFREE of the index; the dictionary always records it. */
	static Integer fillFactor(ExResultSet rs) throws SQLException {
		int free = rs.getInt("FREE_AREA");
		return rs.wasNull() ? null : dev.sqlapp.data.schemas.properties.FillFactorProperty.ofPercentFree(free, -1);
	}

	static int validate(ExResultSet rs, ReferenceColumnCollection columns) throws SQLException {
		int count = rs.getInt("COLUMN_COUNT");
		if (rs.wasNull() || count < 1)
			throw new SQLException("Missing/invalid HiRDB index column count");
		int ordinal = rs.getInt("INDEX_ORDER");
		if (rs.wasNull() || ordinal != columns.size() + 1 || ordinal > count)
			throw new SQLException("Missing/duplicate HiRDB index column ordinal: " + ordinal);
		String name = dev.sqlapp.util.CommonUtils.rtrim(rs.getString("COLUMN_NAME"));
		if (name == null || name.isEmpty() || columns.contains(name))
			throw new SQLException("Missing/duplicate HiRDB index column: " + name);
		String order = dev.sqlapp.util.CommonUtils.rtrim(rs.getString("ASC_DESC"));
		if (!"A".equals(order) && !"D".equals(order))
			throw new SQLException("Unknown HiRDB index order: " + order);
		return count;
	}
}
