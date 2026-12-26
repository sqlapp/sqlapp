/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.postgres.indexusage;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

import dev.sqlapp.data.db.indexusage.IndexInfo;
import dev.sqlapp.data.db.indexusage.IndexInfo.Key;
import dev.sqlapp.data.db.indexusage.IndexInfo.Role;
import dev.sqlapp.data.db.indexusage.IndexUsageRead;
import dev.sqlapp.data.db.indexusage.IndexUsageRead.ForeignKeyInfo;
import dev.sqlapp.data.db.indexusage.IndexUsageReader;
import dev.sqlapp.data.diagnostics.DiagnosticTarget;

/**
 * Index definitions and statistics of PostgreSQL 10 and later. The catalogs and
 * counters are readable by every user. The indexes of partitions that are
 * attached to the index of the partitioned table are counted together with it,
 * because they cannot be dropped alone.
 */
public class PostgresIndexUsageReader implements IndexUsageReader {

	/**
	 * Every crash sets the counters to zero. Until 14 it also sets
	 * {@code pg_stat_database.stats_reset}. From 15 that column can stay null, but
	 * the statistics of the whole server, here of the archiver, get the time of the
	 * crash; a normal restart keeps it.
	 */
	static String environmentSql(final int majorVersion) {
		return "SELECT pg_catalog.now() AS read_at, "
				+ (majorVersion >= 15
						? "GREATEST(d.stats_reset, (SELECT r.stats_reset FROM pg_catalog.pg_stat_archiver r))"
						: "d.stats_reset")
				+ " AS counters_since, pg_catalog.current_setting('track_counts') AS track_counts, "
				+ "pg_catalog.pg_is_in_recovery() AS in_recovery FROM pg_catalog.pg_stat_database d "
				+ "WHERE d.datname = pg_catalog.current_database()";
	}

	static final String FOREIGN_KEYS = "SELECT c.oid, n.nspname AS table_schema, t.relname AS table_name, c.conname, "
			+ "a.attname FROM pg_catalog.pg_constraint c JOIN pg_catalog.pg_class t ON t.oid = c.conrelid "
			+ "JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace "
			+ "CROSS JOIN LATERAL pg_catalog.unnest(c.conkey) WITH ORDINALITY k(attnum, position) "
			+ "JOIN pg_catalog.pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = k.attnum "
			+ "WHERE c.contype = 'f' ORDER BY n.nspname, t.relname, c.conname, c.oid, k.position";

	/** One row for each index column; keys come first. */
	static String indexSql(final int majorVersion) {
		final String keyCount = majorVersion >= 11 ? "i.indnkeyatts" : "i.indnatts";
		return "WITH RECURSIVE tree AS (SELECT c.oid AS root, c.oid AS leaf FROM pg_catalog.pg_index i "
				+ "JOIN pg_catalog.pg_class c ON c.oid = i.indexrelid "
				+ "JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace "
				+ "WHERE NOT c.relispartition AND c.relpersistence <> 't' "
				+ "AND n.nspname NOT IN ('pg_catalog', 'information_schema') AND n.nspname NOT LIKE 'pg\\_toast%' "
				+ "AND n.nspname NOT LIKE 'pg\\_temp%' UNION ALL SELECT t.root, h.inhrelid FROM tree t "
				+ "JOIN pg_catalog.pg_inherits h ON h.inhparent = t.leaf), "
				+ "usage AS (SELECT t.root, "
				+ "SUM(CASE WHEN c.relkind = 'i' THEN pg_catalog.pg_relation_size(t.leaf) ELSE 0 END)::bigint AS size_bytes, "
				+ "SUM(pg_catalog.pg_stat_get_numscans(t.leaf))::bigint AS reads, "
				+ (majorVersion >= 16 ? "MAX(pg_catalog.pg_stat_get_lastscan(t.leaf))"
						: "CAST(NULL AS timestamp with time zone)")
				+ " AS last_read, SUM(pg_catalog.pg_stat_get_tuples_inserted(i.indrelid) "
				+ "+ pg_catalog.pg_stat_get_tuples_updated(i.indrelid) "
				+ "+ pg_catalog.pg_stat_get_tuples_deleted(i.indrelid))::bigint AS writes FROM tree t "
				+ "JOIN pg_catalog.pg_class c ON c.oid = t.leaf JOIN pg_catalog.pg_index i ON i.indexrelid = t.leaf "
				+ "GROUP BY t.root), "
				+ "constraints AS (SELECT k.conindid, bool_or(k.contype = 'p') AS is_primary, "
				+ "bool_or(k.contype IN ('u', 'x')) AS is_constraint, bool_or(k.contype = 'f') AS is_referenced, "
				+ "MAX(CASE WHEN k.contype <> 'f' THEN pg_catalog.pg_get_constraintdef(k.oid) END) AS definition "
				+ "FROM pg_catalog.pg_constraint k WHERE k.conindid <> 0 AND k.contype IN ('p', 'u', 'x', 'f') "
				+ "GROUP BY k.conindid) "
				+ "SELECT i.indexrelid, n.nspname AS table_schema, t.relname AS table_name, c.relname AS index_name, "
				+ "am.amname, i.indisunique, i.indisexclusion, i.indimmediate, i.indisvalid AND i.indislive AS usable, "
				+ "i.indisreplident, " + (majorVersion >= 15 ? "i.indnullsnotdistinct" : "false")
				+ " AS nulls_not_distinct, pg_catalog.pg_get_expr(i.indpred, i.indrelid) AS predicate, "
				+ "k.is_primary, k.is_constraint, k.is_referenced, k.definition AS constraint_definition, "
				+ "u.size_bytes, u.reads, u.last_read, u.writes, a.attnum <= " + keyCount + " AS is_key, "
				+ "ta.attname AS column_name, pg_catalog.pg_get_indexdef(i.indexrelid, a.attnum::int, false) AS key_text, "
				+ "i.indoption[a.attnum - 1] AS option, CASE WHEN NOT o.opcdefault THEN CASE WHEN opn.nspname = "
				+ "'pg_catalog' THEN '' ELSE pg_catalog.quote_ident(opn.nspname) || '.' END "
				+ "|| pg_catalog.quote_ident(o.opcname) END AS operator_class, "
				+ "CASE WHEN i.indcollation[a.attnum - 1] <> COALESCE(ta.attcollation, ty.typcollation) "
				+ "THEN pg_catalog.quote_ident(cn.nspname) || '.' || pg_catalog.quote_ident(co.collname) END AS collation_name, "
				+ "a.attoptions::text AS options FROM usage u JOIN pg_catalog.pg_index i ON i.indexrelid = u.root "
				+ "JOIN pg_catalog.pg_class c ON c.oid = i.indexrelid JOIN pg_catalog.pg_am am ON am.oid = c.relam "
				+ "JOIN pg_catalog.pg_class t ON t.oid = i.indrelid "
				+ "JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace "
				+ "JOIN pg_catalog.pg_attribute a ON a.attrelid = i.indexrelid AND a.attnum > 0 "
				+ "JOIN pg_catalog.pg_type ty ON ty.oid = a.atttypid "
				+ "LEFT JOIN pg_catalog.pg_attribute ta ON ta.attrelid = i.indrelid "
				+ "AND ta.attnum = i.indkey[a.attnum - 1] AND ta.attnum <> 0 "
				+ "LEFT JOIN pg_catalog.pg_opclass o ON o.oid = i.indclass[a.attnum - 1] "
				+ "LEFT JOIN pg_catalog.pg_namespace opn ON opn.oid = o.opcnamespace "
				+ "LEFT JOIN pg_catalog.pg_collation co ON co.oid = i.indcollation[a.attnum - 1] "
				+ "LEFT JOIN pg_catalog.pg_namespace cn ON cn.oid = co.collnamespace "
				+ "LEFT JOIN constraints k ON k.conindid = i.indexrelid "
				+ "ORDER BY n.nspname, t.relname, c.relname, i.indexrelid, a.attnum";
	}

	@Override
	public IndexUsageRead read(final Connection connection, final int timeoutSeconds) throws SQLException {
		final int major = connection.getMetaData().getDatabaseMajorVersion();
		final List<IndexInfo> indexes = new ArrayList<>();
		final List<ForeignKeyInfo> foreignKeys = new ArrayList<>();
		final List<String> notes = new ArrayList<>();
		final Instant readAt;
		final Instant since;
		String unavailable = null;
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(timeoutSeconds);
			try (ResultSet rs = statement.executeQuery(environmentSql(major))) {
				rs.next();
				readAt = instant(rs, "read_at");
				since = instant(rs, "counters_since");
				if (!"on".equals(rs.getString("track_counts"))) {
					unavailable = "The server setting track_counts is off, so reads are not counted.";
				}
				if (rs.getBoolean("in_recovery")) {
					notes.add("This server is a standby. Reads on the primary are not included.");
				}
			}
			try (ResultSet rs = statement.executeQuery(indexSql(major))) {
				Row row = null;
				while (rs.next()) {
					if (row == null || row.id != rs.getLong("indexrelid")) {
						if (row != null) {
							indexes.add(row.build());
						}
						row = new Row(rs, unavailable == null);
					}
					row.add(rs);
				}
				if (row != null) {
					indexes.add(row.build());
				}
			}
			try (ResultSet rs = statement.executeQuery(FOREIGN_KEYS)) {
				long current = -1;
				List<String> columns = new ArrayList<>();
				String[] names = null;
				while (rs.next()) {
					if (names == null || rs.getLong("oid") != current) {
						if (names != null) {
							foreignKeys.add(new ForeignKeyInfo(names[0], names[1], names[2], columns));
						}
						current = rs.getLong("oid");
						names = new String[] { rs.getString("table_schema"), rs.getString("table_name"),
								rs.getString("conname") };
						columns = new ArrayList<>();
					}
					columns.add(rs.getString("attname"));
				}
				if (names != null) {
					foreignKeys.add(new ForeignKeyInfo(names[0], names[1], names[2], columns));
				}
			}
		}
		notes.add("PostgreSQL does not record when an index was created. An index created recently also has no reads.");
		return new IndexUsageRead(indexes, foreignKeys, false, readAt, since, unavailable, true, null,
				List.of("pg_index", "pg_class", "pg_attribute", "pg_constraint", "pg_inherits", "pg_stat_database", "pg_stat_archiver",
						"pg_stat_all_indexes counters", "pg_stat_all_tables counters"),
				notes);
	}

	private static Instant instant(final ResultSet rs, final String column) throws SQLException {
		final OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
		return value == null ? null : value.toInstant();
	}

	/** Key with everything that differs from the default of the column. */
	static String keyText(final String text, final String collation, final String operatorClass, final String options,
			final int option) {
		final StringBuilder key = new StringBuilder(text);
		if (collation != null) {
			key.append(" COLLATE ").append(collation);
		}
		if (operatorClass != null) {
			key.append(' ').append(operatorClass);
		}
		if (options != null) {
			key.append(' ').append(options);
		}
		final boolean descending = (option & 1) != 0;
		final boolean nullsFirst = (option & 2) != 0;
		if (descending) {
			key.append(" DESC");
		}
		if (nullsFirst != descending) {
			key.append(nullsFirst ? " NULLS FIRST" : " NULLS LAST");
		}
		return key.toString();
	}

	private static final class Row {
		private final long id;
		private final DiagnosticTarget target;
		private final String method;
		private final String predicate;
		private final String enforces;
		private final Role role;
		private final boolean usable;
		private final Long size;
		private final Long reads;
		private final Long writes;
		private final Instant lastRead;
		private final List<Key> keys = new ArrayList<>();
		private final List<String> included = new ArrayList<>();

		private Row(final ResultSet rs, final boolean counted) throws SQLException {
			id = rs.getLong("indexrelid");
			target = new DiagnosticTarget(null, rs.getString("table_schema"), "INDEX", rs.getString("table_name"),
					rs.getString("index_name"));
			method = rs.getString("amname");
			predicate = rs.getString("predicate");
			if (rs.getBoolean("indisexclusion")) {
				enforces = rs.getString("constraint_definition");
			} else if (rs.getBoolean("indisunique")) {
				enforces = "UNIQUE" + (rs.getBoolean("nulls_not_distinct") ? " NULLS NOT DISTINCT" : "")
						+ (rs.getBoolean("indimmediate") ? "" : " DEFERRABLE");
			} else {
				enforces = null;
			}
			role = rs.getBoolean("is_primary") ? Role.PRIMARY_KEY
					: rs.getBoolean("is_constraint") ? Role.CONSTRAINT
							: rs.getBoolean("is_referenced") ? Role.FOREIGN_KEY_TARGET
									: rs.getBoolean("indisreplident") ? Role.REPLICA_IDENTITY : Role.NONE;
			usable = rs.getBoolean("usable");
			size = rs.getObject("size_bytes", Long.class);
			reads = counted ? rs.getObject("reads", Long.class) : null;
			writes = counted ? rs.getObject("writes", Long.class) : null;
			lastRead = counted ? instant(rs, "last_read") : null;
		}

		private void add(final ResultSet rs) throws SQLException {
			final String text = rs.getString("key_text");
			if (rs.getBoolean("is_key")) {
				keys.add(new Key(rs.getString("column_name"), keyText(text, rs.getString("collation_name"),
						rs.getString("operator_class"), rs.getString("options"), rs.getInt("option"))));
			} else {
				included.add(rs.getString("column_name"));
			}
		}

		private IndexInfo build() {
			return new IndexInfo(target, method, true, "btree".equals(method), keys, included, predicate, enforces,
					role, usable, size, reads, writes, lastRead, null);
		}
	}
}
