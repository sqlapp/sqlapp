/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb;

/** TiDB server identity. */
public interface TiDB {
	/**
	 * Specifics key of a primary key constraint: {@code CLUSTERED} or
	 * {@code NONCLUSTERED}. A TiDB primary key cannot change between the two after
	 * the table exists, and the server default depends on
	 * {@code tidb_enable_clustered_index}, so the reader always records it.
	 */
	String CLUSTERED = "tidb_clustered";

	/**
	 * Specifics key of a BIGINT primary key column: its {@code AUTO_RANDOM} shard
	 * bits, optionally followed by the range bits, as in {@code 5} or
	 * {@code 5, 54}.
	 */
	String AUTO_RANDOM = "tidb_auto_random";

	/** Specifics key of a table: its {@code SHARD_ROW_ID_BITS} table option. */
	String SHARD_ROW_ID_BITS = "SHARD_ROW_ID_BITS";
	String AUTO_ID_CACHE = "AUTO_ID_CACHE";
	String PRE_SPLIT_REGIONS = "PRE_SPLIT_REGIONS";
	String TTL_COLUMN = "tidb_ttl_column";
	String TTL_INTERVAL = "tidb_ttl_interval";
	String TTL_UNIT = "tidb_ttl_unit";
	String TTL_ENABLE = "TTL_ENABLE";
	String TTL_JOB_INTERVAL = "TTL_JOB_INTERVAL";
	String PLACEMENT_POLICY = "PLACEMENT_POLICY";
	String PLACEMENT_POLICY_PREFIX = "tidb_placement_policy.";
	String TIFLASH_REPLICAS = "tidb_tiflash_replicas";
	String TIFLASH_LABELS = "tidb_tiflash_labels";
}
