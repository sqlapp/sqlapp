/* Copyright (C) 2026-2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.oceanbase.mysql.partition;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.dialect.mysql.partition.MySqlPartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionOperation;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/**
 * Partition maintenance DDL factory for OceanBase 4.2+ MySQL mode.
 * <p>
 * Supports adding RANGE / RANGE COLUMNS partitions above the highest bound
 * ({@code ALTER TABLE ... ADD PARTITION}) and dropping expired partitions
 * directly ({@code ALTER TABLE ... DROP PARTITION}).
 * <p>
 * Splitting a {@code MAXVALUE} partition ({@code REORGANIZE PARTITION}) is not
 * supported because OceanBase fails when the partition key is not a primary-key
 * prefix. {@code DETACH} ({@code EXCHANGE PARTITION}) is not supported because
 * OceanBase rejects {@code WITHOUT VALIDATION} and has no
 * {@code INFORMATION_SCHEMA.INNODB_TABLES} table-id catalog.
 */
public class OceanBaseMySqlPartitionDdlFactory extends MySqlPartitionDdlFactory {
	/** Creates the factory. */
	public OceanBaseMySqlPartitionDdlFactory() {
	}

	@Override
	public Set<PartitionOperation> supportedOperations() {
		return EnumSet.of(PartitionOperation.CREATE_RANGE, PartitionOperation.DROP_PARTITION,
				PartitionOperation.INITIALIZE, PartitionOperation.INITIALIZE_HASH_SUBPARTITION);
	}

	@Override
	public boolean finishesPendingDetaches() {
		return false;
	}

	@Override
	public List<SqlOperation> createPartition(final Table parent, final Table partition, final PartitionBound bound) {
		final String sql = "ALTER TABLE " + name(parent) + " ADD PARTITION ("
				+ definition(parent, partition.getName(), bound) + ")";
		return List.of(new SqlOperation(sql, SqlType.ADD_PARTITION, partition));
	}

	@Override
	public List<SqlOperation> dropPartition(final Table parent, final Table partition) {
		if (partition == null || partition.getName() == null || partition.getName().isBlank()) {
			throw new IllegalArgumentException("OceanBase partition name is required");
		}
		final String sql = "ALTER TABLE " + name(parent) + " DROP PARTITION " + quote(partition.getName());
		return List.of(new SqlOperation(sql, SqlType.DROP_PARTITION, partition));
	}

	@Override
	public List<SqlOperation> splitUnboundedPartition(final Table parent, final Table partition,
			final PartitionBound bound, final String unbounded) {
		throw new IllegalArgumentException(
				"OceanBase partition maintenance does not support splitting MAXVALUE partitions with REORGANIZE PARTITION");
	}

	@Override
	public List<SqlOperation> detachPartition(final Table parent, final Table partition, final DetachMode mode) {
		throw new IllegalArgumentException(
				"OceanBase partition maintenance does not support DETACH PARTITION; use DROP_PARTITION");
	}

	@Override
	public List<SqlOperation> archiveTable(final Table table, final String schemaName) {
		throw new IllegalArgumentException(
				"OceanBase partition maintenance does not support archiving detached tables");
	}

	@Override
	public List<SqlOperation> dropTable(final Table table) {
		throw new IllegalArgumentException(
				"OceanBase partition maintenance does not support dropping detached tables");
	}
}
