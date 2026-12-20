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
package com.sqlapp.data.db.dialect.hirdb.metadata;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.sqlapp.data.db.dialect.Dialect;
import com.sqlapp.data.db.metadata.TableSpaceFileReader;
import com.sqlapp.data.db.metadata.TableSpaceReader;
import com.sqlapp.data.parameter.ParametersContext;
import com.sqlapp.data.schemas.ProductVersionInfo;
import com.sqlapp.data.schemas.TableSpace;
import com.sqlapp.jdbc.ExResultSet;

/**
 * Reads RD-area definitions in one catalog query, without reading physical
 * files.
 */
public class HiRDBTableSpaceReader extends TableSpaceReader {
	/**
	 * Creates the reader.
	 * 
	 * @param dialect owning dialect
	 */
	public HiRDBTableSpaceReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<TableSpace> doGetAll(Connection connection, ParametersContext context, ProductVersionInfo version) {
		var result = new ArrayList<TableSpace>();
		execute(connection, getSqlNodeCache().getString("tableSpaces.sql"), context, new HiRDBResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				String type = getString(rs, "RDAREA_TYPE");
				if (!Set.of("M", "D", "S", "W", "U", "P", "L", "R", "K", "A").contains(type == null ? "" : type))
					throw new SQLException("Unknown HiRDB RD-area type: " + type);
				if (getReaderOptions().isExcludeSystemObjects() && !Set.of("W", "U", "L", "A").contains(type))
					return;
				var area = new TableSpace(getString(rs, "RDAREA_NAME"));
				for (String field : List.of("SERVER_NAME", "RDAREA_TYPE", "PAGE_SIZE", "SEGMENT_SIZE", "FILE_COUNT",
						"RDAREA_ID", "SHARED", "TEMPORARY_ATTR")) {
					String value = getString(rs, field);
					if (value != null)
						area.getSpecifics().put("hirdb." + field, value);
				}
				result.add(area);
			}
		});
		return result;
	}

	@Override
	protected TableSpaceFileReader newTableSpaceFileReader() {
		return null;
	}
}
