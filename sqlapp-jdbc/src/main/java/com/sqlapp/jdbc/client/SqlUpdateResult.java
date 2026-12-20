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

import java.util.List;
import java.util.Map;

/**
 * Update count and driver-reported generated keys of one SQL execution. Key
 * rows are in driver order, without assuming one key per input row. Values are
 * detached as for {@link SqlStatement#query()}. With a joined transaction,
 * success does not mean the transaction has committed.
 */
public record SqlUpdateResult(long updateCount, List<Map<String, Object>> generatedKeys) {
	public SqlUpdateResult {
		generatedKeys = generatedKeys.stream()
				.map(row -> java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(row))).toList();
	}
}
