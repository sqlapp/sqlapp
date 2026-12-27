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

package dev.sqlapp.data.db.dialect.oracle.metadata;

import java.sql.SQLException;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.MaterializedViewLog;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.util.DateUtils;

/**
 * Oracle11gR2のマテビューログファクトリ
 * 
 * @author satoh
 *
 */
public class Oracle11gR2MaterializedViewLogReader extends OracleMaterializedViewLogReader {

	protected Oracle11gR2MaterializedViewLogReader(Dialect dialect) {
		super(dialect);
	}

	protected MaterializedViewLog createMaterializedViewLog(ExResultSet rs, ResultSetNextHandler handler) throws SQLException {
		MaterializedViewLog obj = super.createMaterializedViewLog(rs, handler);
		obj.setPurgeInterval(getString(rs, "PURGE_INTERVAL"));
		obj.setPurgeAsynchronous("YES".equalsIgnoreCase(getString(rs, "PURGE_ASYNCHRONOUS")));
		obj.setPurgeDeferred("YES".equalsIgnoreCase(getString(rs, "PURGE_DEFERRED")));
		obj.setPurgeStart(DateUtils.toLocalDateTime(rs.getTimestamp("PURGE_START")));
		obj.setCommitScnBased("YES".equalsIgnoreCase(getString(rs, "COMMIT_SCN_BASED")));
		this.setStatistics(rs, "LAST_PURGE_DATE", obj);
		this.setStatistics(rs, "LAST_PURGE_STATUS", obj);
		this.setStatistics(rs, "NUM_ROWS_PURGED", obj);
		return obj;
	}
}
