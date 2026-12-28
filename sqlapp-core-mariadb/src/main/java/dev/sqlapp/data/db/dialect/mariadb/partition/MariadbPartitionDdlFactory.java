/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mariadb.partition;

import java.util.List;

import dev.sqlapp.data.db.dialect.mysql.partition.MySqlPartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/**
 * The SQL of partition maintenance on MariaDB 10.5 and later.
 * <ul>
 * <li>Creation and {@code MAXVALUE} splits reuse MySQL-compatible
 * {@code ALTER TABLE ... ADD PARTITION} and {@code REORGANIZE PARTITION}
 * statements.</li>
 * <li>MariaDB 10.7 and later ({@code nativeConvert = true}) detach a partition
 * atomically in a single statement with
 * {@code ALTER TABLE ... CONVERT PARTITION ... TO TABLE}.</li>
 * <li>MariaDB 10.5 and 10.6 ({@code nativeConvert = false}) detach via the
 * 6-step {@code CREATE TABLE LIKE} / {@code REMOVE PARTITIONING} /
 * {@code EXCHANGE PARTITION} / {@code DROP PARTITION} workflow with
 * {@link DetachMode#FINALIZE} recovery.</li>
 * </ul>
 * See {@code docs/development/partition-mariadb.md}.
 */
public class MariadbPartitionDdlFactory extends MySqlPartitionDdlFactory {

	private final boolean nativeConvert;

	/**
	 * @param nativeConvert {@code true} for MariaDB 10.7+ native
	 *                      {@code CONVERT PARTITION ... TO TABLE}; {@code false}
	 *                      for MariaDB 10.5/10.6 exchange-based detach
	 */
	public MariadbPartitionDdlFactory(boolean nativeConvert) {
		this.nativeConvert = nativeConvert;
	}

	/**
	 * @return {@code true} when using MariaDB 10.7+
	 *         {@code CONVERT PARTITION ... TO TABLE}
	 */
	public boolean usesNativeConvert() {
		return nativeConvert;
	}

	@Override
	public boolean finishesPendingDetaches() {
		return !nativeConvert;
	}

	@Override
	public String detachPreconditionDescription() {
		return nativeConvert
				? "The partition is converted into a standalone table atomically (CONVERT PARTITION ... TO TABLE); no table with its name may exist."
				: super.detachPreconditionDescription();
	}

	/**
	 * MariaDB's {@code ALTER TABLE} grammar does not allow {@code ALGORITHM=...} or
	 * {@code LOCK=...} clauses before {@code ADD PARTITION}; InnoDB adds the new
	 * partition in place.
	 */
	@Override
	public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
		String sql = "ALTER TABLE " + name(parent) + " ADD PARTITION (" + definition(parent, partition.getName(), bound)
				+ ")";
		return List.of(new SqlOperation(sql, SqlType.ADD_PARTITION, partition));
	}

	/**
	 * MariaDB's {@code ALTER TABLE} grammar does not allow a {@code LOCK=...}
	 * clause before {@code REORGANIZE PARTITION}.
	 */
	@Override
	public List<SqlOperation> splitUnboundedPartition(Table parent, Table partition, PartitionBound bound,
			String unbounded) {
		String sql = "ALTER TABLE " + name(parent) + " REORGANIZE PARTITION " + quote(unbounded) + " INTO ("
				+ definition(parent, partition.getName(), bound) + ", PARTITION " + quote(unbounded)
				+ " VALUES LESS THAN (MAXVALUE))";
		return List.of(new SqlOperation(sql, SqlType.ADD_PARTITION, partition));
	}

	@Override
	public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
		if (mode == DetachMode.CONCURRENTLY) {
			throw new IllegalArgumentException("MariaDB has no concurrent detach");
		}
		if (!nativeConvert) {
			return super.detachPartition(parent, partition, mode);
		}
		if (mode == DetachMode.FINALIZE) {
			throw new IllegalArgumentException(
					"MariaDB 10.7+ detaches atomically with CONVERT PARTITION; there is no pending detach to finalize");
		}
		String table = name(parent);
		String detached = quote(parent.getSchemaName()) + "." + quote(partition.getName());
		String sql = "ALTER TABLE " + table + " CONVERT PARTITION " + quote(partition.getName()) + " TO TABLE "
				+ detached;
		return List.of(new SqlOperation(sql, SqlType.ALTER, partition));
	}

	/**
	 * MariaDB refuses {@code RENAME TABLE} while {@code LOCK TABLES} is held (error
	 * 1192). {@code ALTER TABLE ... RENAME TO} moves the table to the archive
	 * database under {@code LOCK TABLES ... WRITE} and preserves its InnoDB
	 * {@code TABLE_ID}.
	 */
	@Override
	public List<SqlOperation> archiveTable(Table table, String schemaName) {
		return List.of(new SqlOperation(
				"ALTER TABLE " + name(table) + " RENAME TO " + quote(schemaName) + "." + quote(table.getName()),
				SqlType.ALTER));
	}
}
