/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.cockroach.indexusage;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.sqlapp.data.db.indexusage.IndexInfo;
import dev.sqlapp.data.db.indexusage.IndexInfo.Key;
import dev.sqlapp.data.db.indexusage.IndexInfo.Role;
import dev.sqlapp.data.db.indexusage.IndexUsageRead;
import dev.sqlapp.data.db.indexusage.IndexUsageRead.ForeignKeyInfo;
import dev.sqlapp.data.db.indexusage.IndexUsageReader;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * Reads index definitions and usage statistics for CockroachDB 24.3 and later
 * from {@code crdb_internal.table_indexes},
 * {@code crdb_internal.index_usage_statistics}, and {@code pg_catalog}.
 * <p>
 * CockroachDB records {@code total_reads} and {@code last_read} per index, but
 * does not expose per-index write counts, index size in bytes, or counter reset
 * timestamps in these views; those fields are reported as unknown ({@code null}).
 */
public class CockroachIndexUsageReader implements IndexUsageReader {

	private static final String USER_SCHEMAS = "n.nspname NOT IN ('pg_catalog', 'information_schema', 'crdb_internal', 'pg_extension') "
			+ "AND n.nspname NOT LIKE 'pg\\_toast%' AND n.nspname NOT LIKE 'pg\\_temp%'";

	static final String FOREIGN_KEYS = "SELECT c.oid, n.nspname AS table_schema, t.relname AS table_name, c.conname, "
			+ "a.attname FROM pg_catalog.pg_constraint c "
			+ "JOIN pg_catalog.pg_class t ON t.oid = c.conrelid "
			+ "JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace "
			+ "CROSS JOIN LATERAL pg_catalog.unnest(c.conkey) WITH ORDINALITY k(attnum, position) "
			+ "JOIN pg_catalog.pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = k.attnum "
			+ "WHERE c.contype = 'f' AND " + USER_SCHEMAS
			+ " ORDER BY n.nspname, t.relname, c.conname, c.oid, k.position";

	static final String INDEXES = "WITH constraints AS ("
			+ "SELECT k.conindid, bool_or(k.contype = 'p') AS is_primary, "
			+ "bool_or(k.contype = 'u') AS is_constraint, bool_or(k.contype = 'f') AS is_referenced "
			+ "FROM pg_catalog.pg_constraint k WHERE k.conindid <> 0 AND k.contype IN ('p', 'u', 'f') "
			+ "GROUP BY k.conindid) "
			+ "SELECT i.indexrelid, n.nspname AS table_schema, t.relname AS table_name, c.relname AS index_name, "
			+ "i.indisunique, i.indisprimary, i.indisvalid, i.indnkeyatts, "
			+ "pg_catalog.pg_get_expr(i.indpred, i.indrelid) AS predicate, "
			+ "COALESCE(k.is_primary, false) AS con_primary, "
			+ "COALESCE(k.is_constraint, false) AS con_constraint, "
			+ "COALESCE(k.is_referenced, false) AS con_referenced, "
			+ "ti.is_inverted, ti.is_sharded, ti.is_visible, "
			+ "u.total_reads, u.last_read, "
			+ "ia.attname AS column_name, "
			+ "CASE WHEN (i.indoption[ia.attnum - 1] & 1) <> 0 THEN 'DESC' ELSE 'ASC' END AS column_direction, "
			+ "CASE WHEN ia.attnum <= i.indnkeyatts THEN 'key' ELSE 'storing' END AS column_type "
			+ "FROM pg_catalog.pg_index i "
			+ "JOIN pg_catalog.pg_class c ON c.oid = i.indexrelid "
			+ "JOIN pg_catalog.pg_class t ON t.oid = i.indrelid "
			+ "JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace "
			+ "JOIN crdb_internal.table_indexes ti ON ti.descriptor_id = t.oid AND ti.index_name = c.relname "
			+ "LEFT JOIN crdb_internal.index_usage_statistics u "
			+ "ON u.table_id = ti.descriptor_id AND u.index_id = ti.index_id "
			+ "LEFT JOIN pg_catalog.pg_attribute ia ON ia.attrelid = i.indexrelid AND ia.attnum > 0 "
			+ "LEFT JOIN constraints k ON k.conindid = i.indexrelid "
			+ "WHERE t.relkind IN ('r', 'm') AND " + USER_SCHEMAS
			+ " ORDER BY n.nspname, t.relname, c.relname, i.indexrelid, ia.attnum";

	@Override
	public IndexUsageRead read(final Connection connection, final int timeoutSeconds) throws SQLException {
		final Instant readAt;
		final List<IndexInfo> indexes = new ArrayList<>();
		final List<ForeignKeyInfo> foreignKeys = new ArrayList<>();
		final List<String> notes = List.of(
				"CockroachDB crdb_internal.index_usage_statistics does not record per-index write counts, index byte size, or counter reset timestamps; those values are reported as unknown.",
				"Index read counters are node-local and reset on node restart.");
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			try (ResultSet rs = statement.executeQuery("SELECT clock_timestamp()")) {
				rs.next();
				readAt = instant(rs, 1);
			}
			try (ResultSet rs = statement.executeQuery(INDEXES)) {
				final Map<Long, IndexAccumulator> grouped = new LinkedHashMap<>();
				while (rs.next()) {
					final long oid = rs.getLong("indexrelid");
					final IndexAccumulator acc = grouped.computeIfAbsent(oid, k -> new IndexAccumulator(rs));
					acc.addColumn(rs);
				}
				for (final IndexAccumulator acc : grouped.values()) {
					indexes.add(acc.build());
				}
			}
			try (ResultSet rs = statement.executeQuery(FOREIGN_KEYS)) {
				long current = -1;
				String schema = null;
				String table = null;
				String name = null;
				List<String> columns = new ArrayList<>();
				while (rs.next()) {
					final long oid = rs.getLong("oid");
					if (oid != current) {
						if (current != -1) {
							foreignKeys.add(new ForeignKeyInfo(schema, table, name, columns));
						}
						current = oid;
						schema = rs.getString("table_schema");
						table = rs.getString("table_name");
						name = rs.getString("conname");
						columns = new ArrayList<>();
					}
					columns.add(rs.getString("attname"));
				}
				if (current != -1) {
					foreignKeys.add(new ForeignKeyInfo(schema, table, name, columns));
				}
			}
		}
		return new IndexUsageRead(indexes, foreignKeys, false, readAt, null, null, false, null,
				List.of("crdb_internal.table_indexes", "crdb_internal.index_usage_statistics",
						"pg_catalog.pg_attribute", "pg_catalog.pg_index", "pg_catalog.pg_constraint"),
				notes);
	}

	private static final class IndexAccumulator {
		private final DiagnosticTarget target;
		private final String method;
		private final boolean prefixSearch;
		private final String condition;
		private final String enforces;
		private final Role role;
		private final boolean usable;
		private final Long reads;
		private final Instant lastRead;
		private final List<Key> keys = new ArrayList<>();
		private final List<String> included = new ArrayList<>();

		IndexAccumulator(final ResultSet rs) {
			try {
				this.target = new DiagnosticTarget(null, rs.getString("table_schema"), "INDEX",
						rs.getString("table_name"), rs.getString("index_name"));
				final boolean inverted = rs.getBoolean("is_inverted");
				final boolean sharded = rs.getBoolean("is_sharded");
				if (inverted) {
					this.method = "inverted";
					this.prefixSearch = false;
				} else if (sharded) {
					this.method = "btree (hash-sharded)";
					this.prefixSearch = false;
				} else {
					this.method = "btree";
					this.prefixSearch = true;
				}
				this.condition = rs.getString("predicate");
				final boolean unique = rs.getBoolean("indisunique");
				this.enforces = unique ? "UNIQUE" : null;
				final boolean primary = rs.getBoolean("indisprimary") || rs.getBoolean("con_primary");
				final boolean referenced = rs.getBoolean("con_referenced");
				final boolean constraint = rs.getBoolean("con_constraint");
				if (primary) {
					this.role = Role.PRIMARY_KEY;
				} else if (referenced) {
					this.role = Role.FOREIGN_KEY_TARGET;
				} else if (constraint) {
					this.role = Role.CONSTRAINT;
				} else {
					this.role = Role.NONE;
				}
				this.usable = rs.getBoolean("indisvalid") && rs.getBoolean("is_visible");
				final long rawReads = rs.getLong("total_reads");
				this.reads = rs.wasNull() ? null : rawReads;
				this.lastRead = instant(rs, "last_read");
			} catch (SQLException e) {
				throw new IllegalStateException(e);
			}
		}

		void addColumn(final ResultSet rs) throws SQLException {
			final String columnName = rs.getString("column_name");
			if (columnName == null) {
				return;
			}
			final String columnType = rs.getString("column_type");
			if ("STORING".equalsIgnoreCase(columnType)) {
				included.add(columnName);
				return;
			}
			final String direction = rs.getString("column_direction");
			final String text = "DESC".equalsIgnoreCase(direction) ? columnName + " DESC" : columnName;
			keys.add(new Key(columnName, text));
		}

		IndexInfo build() {
			return new IndexInfo(target, method, !keys.isEmpty(), prefixSearch, keys, included, condition, enforces,
					role, usable, null, reads, null, lastRead, null);
		}
	}

	private static Instant instant(final ResultSet rs, final int index) throws SQLException {
		final Object value = rs.getObject(index);
		return toInstant(value);
	}

	private static Instant instant(final ResultSet rs, final String column) throws SQLException {
		final Object value = rs.getObject(column);
		return toInstant(value);
	}

	private static Instant toInstant(final Object value) {
		if (value == null) {
			return null;
		}
		if (value instanceof OffsetDateTime odt) {
			return odt.toInstant();
		}
		if (value instanceof Timestamp ts) {
			return ts.toInstant();
		}
		if (value instanceof Instant i) {
			return i;
		}
		return Instant.parse(value.toString());
	}
}
