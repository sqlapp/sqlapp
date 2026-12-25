/**
 * Copyright (C) 2026-2026 Tatsuo Satoh &lt;multisqllib@gmail.com&gt;
 *
 * This file is part of sqlapp-jdbc.
 *
 * sqlapp-jdbc is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * sqlapp-jdbc is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with sqlapp-jdbc.  If not, see &lt;http://www.gnu.org/licenses/&gt;.
 */

package dev.sqlapp.jdbc.client;

import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Reads a complete query result, initially positioned before its first row. The
 * client closes JDBC resources after the callback, also on failure. Do not
 * close or retain the result set, statement or connection; return detached
 * values.
 * 
 * @param <T> extracted result type
 */
@FunctionalInterface
public interface ResultSetExtractor<T> {
	T extract(ResultSet resultSet) throws SQLException;
}
