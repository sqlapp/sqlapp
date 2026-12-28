/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.clickhouse.partition;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.clickhouse.util.ClickHouseSqlBuilder;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionOperation;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/**
 * Partition maintenance DDL factory for ClickHouse 24.8+ (Phase 1:
 * {@code DROP_PARTITION}).
 */
public class ClickHousePartitionDdlFactory implements PartitionDdlFactory {

	private final Dialect dialect;

	public ClickHousePartitionDdlFactory(Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public Set<PartitionOperation> supportedOperations() {
		return EnumSet.of(PartitionOperation.DROP_PARTITION, PartitionOperation.MOVE_PARTITION);
	}

	@Override
	public boolean usesInJvmRunLock() {
		return true;
	}

	@Override
	public boolean isCreateTransactional() {
		return false;
	}

	@Override
	public boolean requiresNoTransaction(DetachMode mode) {
		return true;
	}

	@Override
	public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
		throw new IllegalArgumentException("ClickHouse creates partitions automatically on INSERT");
	}

	@Override
	public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
		throw new IllegalArgumentException("ClickHouse DETACH PARTITION is not supported in v1");
	}

	@Override
	public List<SqlOperation> dropPartition(Table parent, Table partition) {
		if (partition == null || partition.getName() == null || partition.getName().isBlank()) {
			throw new IllegalArgumentException("ClickHouse partition_id is required");
		}
		ClickHouseSqlBuilder builder = (ClickHouseSqlBuilder) dialect.createSqlBuilder();
		builder.alter().table().space().name(parent, true)._add(" DROP PARTITION ID ")
				._add(sqlStringLiteral(partition.getName()));
		return List.of(new SqlOperation(builder.toString(), SqlType.DROP_PARTITION, partition));
	}

	@Override
	public List<SqlOperation> movePartition(Table parent, Table partition, Table targetTable) {
		if (partition == null || partition.getName() == null || partition.getName().isBlank()) {
			throw new IllegalArgumentException("ClickHouse partition_id is required");
		}
		if (targetTable == null || targetTable.getName() == null || targetTable.getName().isBlank()) {
			throw new IllegalArgumentException("ClickHouse MOVE target table is required");
		}
		ClickHouseSqlBuilder builder = (ClickHouseSqlBuilder) dialect.createSqlBuilder();
		builder.alter().table().space().name(parent, true)._add(" MOVE PARTITION ID ")
				._add(sqlStringLiteral(partition.getName()))._add(" TO TABLE ").name(targetTable, true);
		return List.of(new SqlOperation(builder.toString(), SqlType.ALTER, partition));
	}

	static String sqlStringLiteral(String value) {
		return "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'";
	}
}
