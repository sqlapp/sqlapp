/**
 * Copyright (C) 2007-2017 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-core.
 *
 * sqlapp-core is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-core is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-core.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.sql;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.jdbc.sql.node.SqlNode;
import dev.sqlapp.jdbc.sql.node.TwoWaySqlParser;

/**
 * 2-way SQL template parser.
 */
public class SqlParser {

	private static final SqlParser instance = new SqlParser();

	public static SqlParser getInstance() {
		return instance;
	}

	private SqlParser() {
	}

	/**
	 * Parses a 2-way SQL template using the given dialect's lexical settings.
	 */
	public SqlNode parse(final Dialect dialect, final String sql) {
		return TwoWaySqlParser.parse(dialect, null, sql);
	}

	/**
	 * Parses a 2-way SQL template with an associated {@link SqlType}.
	 */
	public SqlNode parse(final Dialect dialect, final SqlType sqlType, final String sql) {
		return TwoWaySqlParser.parse(dialect, sqlType, sql);
	}

	/**
	 * Parses a {@link SqlOperation}'s SQL text.
	 */
	public SqlNode parse(final Dialect dialect, final SqlOperation sqlOperation) {
		return TwoWaySqlParser.parse(dialect, sqlOperation.getSqlType(), sqlOperation.getSqlText());
	}
}
