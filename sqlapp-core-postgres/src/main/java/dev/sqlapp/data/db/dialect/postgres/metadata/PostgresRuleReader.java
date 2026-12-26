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

import static dev.sqlapp.util.CommonUtils.list;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.postgres.Postgres91;
import dev.sqlapp.data.db.dialect.postgres.sql.PostgresCreateRuleFactory;
import dev.sqlapp.data.db.metadata.RuleReader;
import dev.sqlapp.data.parameter.ParametersContext;
import dev.sqlapp.data.schemas.ProductVersionInfo;
import dev.sqlapp.data.schemas.Rule;
import dev.sqlapp.jdbc.ExResultSet;
import dev.sqlapp.jdbc.sql.ResultSetNextHandler;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Postgresのルール読み込み
 * 
 * @author satoh
 * 
 */
public class PostgresRuleReader extends RuleReader {

	protected PostgresRuleReader(Dialect dialect) {
		super(dialect);
	}

	@Override
	protected List<Rule> doGetAll(Connection connection, ParametersContext context,
			final ProductVersionInfo productVersionInfo) {
		SqlNode node = getSqlSqlNode(productVersionInfo);
		final List<Rule> result = list();
		execute(connection, node, context, new ResultSetNextHandler() {
			@Override
			public void handleResultSetNext(ExResultSet rs) throws SQLException {
				Rule obj = new Rule(getString(rs, "rulename"));
				// obj.setCatalogName(getString(rs, "rule_catalog"));
				obj.setSchemaName(getString(rs, "schemaname"));
				obj.setTableName(getString(rs, "tablename"));
				obj.setDefinition(getString(rs, "definition"));
				if (getDialect() instanceof Postgres91) {
					obj.setRemarks(getString(rs, "remarks"));
					String enabled = getString(rs, "ev_enabled");
					if (!"O".equals(enabled)) {
						obj.getSpecifics().put(PostgresCreateRuleFactory.ENABLED_KEY, enabled);
					}
				}
				result.add(obj);
			}
		});
		return result;
	}

	/**
	 * The query for PostgreSQL 9.1 and later also reads the comment and the enabled
	 * state, and leaves out the rules of extension relations, which the extension
	 * creates.
	 */
	protected SqlNode getSqlSqlNode(ProductVersionInfo productVersionInfo) {
		return getSqlNodeCache()
				.getString(getDialect() instanceof Postgres91 ? "rules91.sql" : "rules.sql");
	}
}
