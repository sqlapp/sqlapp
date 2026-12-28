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

package dev.sqlapp.data.db.dialect.postgres.metadata;

import java.sql.SQLException;
import java.util.Map;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.jdbc.ExResultSet;

/**
 * Postgres8.2 Table Reader
 * 
 * @author satoh
 * 
 */
public class Postgres82TableReader extends PostgresTableReader {

	protected Postgres82TableReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected Table createTable(ExResultSet rs) throws SQLException {
		Table obj = super.createTable(rs);
		obj.setTableSpaceName(getString(rs, "spcname"));
		Map<String, String> options = PostgresUtils.parseRelOption(getString(rs, "reloptions"));
		options.forEach((name, value) -> {
			if (STORAGE_PARAMETERS.contains(name)) {
				obj.getSpecifics().put(name, value);
			}
		});
		return obj;
	}

	/**
	 * The storage parameters kept as table specifics under their own names, the
	 * set PostgreSQL 10 and later read as well. Before 10 only the values set on
	 * the table are known; from 10 on the autovacuum entries also carry the
	 * server settings a table does not override.
	 */
	static final java.util.Set<String> STORAGE_PARAMETERS = java.util.Set.of("fillfactor", "autovacuum_enabled",
			"autovacuum_vacuum_threshold", "autovacuum_vacuum_scale_factor", "autovacuum_vacuum_cost_delay",
			"autovacuum_vacuum_cost_limit", "autovacuum_freeze_min_age", "autovacuum_freeze_max_age",
			"autovacuum_freeze_table_age", "autovacuum_multixact_freeze_min_age",
			"autovacuum_multixact_freeze_max_age", "autovacuum_multixact_freeze_table_age",
			"autovacuum_analyze_threshold", "autovacuum_analyze_scale_factor");

}
