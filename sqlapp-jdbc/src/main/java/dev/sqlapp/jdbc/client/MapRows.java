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

import java.sql.Array;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLXML;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Shared map mapping for queries and generated keys. */
final class MapRows {
	private MapRows() {
	}

	static RowMapper<Map<String, Object>> mapper(final ResultSetMetaData metadata, final String identity)
			throws SQLException {
		final List<String> labels = new ArrayList<>();
		final Set<String> seen = new HashSet<>();
		for (int i = 1; i <= metadata.getColumnCount(); i++) {
			final String label = metadata.getColumnLabel(i);
			if (label == null || label.isBlank() || !seen.add(label.toLowerCase(Locale.ROOT))) {
				throw new ResultMappingException("Map results need non-empty, unique column labels ignoring case;"
						+ " alias the duplicate or unnamed column: " + label, identity, null);
			}
			labels.add(label);
		}
		return (rs, rowNumber) -> {
			final Map<String, Object> row = new LinkedHashMap<>();
			for (int i = 0; i < labels.size(); i++) {
				row.put(labels.get(i), detach(rs.getObject(i + 1)));
			}
			return Collections.unmodifiableMap(row);
		};
	}

	static List<Map<String, Object>> read(final ResultSet rs, final ResultSetMetaData metaData, final String identity)
			throws SQLException {
		final RowMapper<Map<String, Object>> mapper = mapper(metaData, identity);
		final List<Map<String, Object>> rows = new ArrayList<>();
		while (rs.next()) {
			rows.add(mapper.mapRow(rs, rows.size()));
		}
		return rows;
	}

	@FunctionalInterface
	private interface Resource extends AutoCloseable {
		@Override
		void close() throws SQLException;
	}

	private static Object detach(final Object value) throws SQLException {
		if (value instanceof final Blob blob) {
			try (Resource resource = blob::free) {
				return blob.getBytes(1, Math.toIntExact(blob.length()));
			}
		}
		if (value instanceof final Clob clob) {
			try (Resource resource = clob::free) {
				return clob.getSubString(1, Math.toIntExact(clob.length()));
			}
		}
		if (value instanceof final SQLXML xml) {
			try (Resource resource = xml::free) {
				return xml.getString();
			}
		}
		if (value instanceof final Array array) {
			try (Resource resource = array::free) {
				return detach(array.getArray());
			}
		}
		if (value instanceof final Object[] values) {
			final Object[] detached = new Object[values.length];
			for (int i = 0; i < values.length; i++) {
				detached[i] = detach(values[i]);
			}
			return detached;
		}
		return value;
	}
}
