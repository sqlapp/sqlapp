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

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.jdbc.sql.node.SqlNode;

/**
 * Thread-safe, least-recently-used cache of parsed inline SQL. It is bounded
 * because applications may build SQL text dynamically.
 */
final class SqlTextCache {

	private record Key(String text, Dialect dialect) {
	}

	private final int maxSize;
	/** Access-ordered; guarded by itself. */
	private final Map<Key, SqlNode> nodes = new LinkedHashMap<>(16, 0.75f, true);

	SqlTextCache(final int maxSize) {
		this.maxSize = maxSize;
	}

	/**
	 * Returns the cached node or parses it. Parsing runs outside the lock, so that
	 * a slow parse does not block other statements; threads racing for the same new
	 * text may parse it more than once. A failed parse is not cached.
	 */
	SqlNode get(final String text, final Dialect dialect, final Supplier<SqlNode> parser) {
		if (maxSize == 0) {
			return parser.get();
		}
		final Key key = new Key(text, dialect);
		synchronized (nodes) {
			final SqlNode cached = nodes.get(key);
			if (cached != null) {
				return cached;
			}
		}
		final SqlNode parsed = parser.get();
		synchronized (nodes) {
			final SqlNode existing = nodes.putIfAbsent(key, parsed);
			if (existing != null) {
				return existing;
			}
			if (nodes.size() > maxSize) {
				nodes.remove(nodes.keySet().iterator().next());
			}
			return parsed;
		}
	}

	int size() {
		synchronized (nodes) {
			return nodes.size();
		}
	}
}
