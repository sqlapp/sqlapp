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

package com.sqlapp.jdbc.client;

import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Processes one result set, initially positioned before its first row, without
 * retaining its rows in the client. Called also for an empty result. Advance
 * the cursor inside the callback; returning early closes it and continues the
 * call. Do not close or retain the result, statement or connection, or execute
 * another statement on that connection while the callback runs. Consume LOB
 * streams here. The client closes JDBC resources on return or failure.
 */
@FunctionalInterface
public interface ResultSetConsumer {
	void accept(ResultSet resultSet) throws SQLException;
}
