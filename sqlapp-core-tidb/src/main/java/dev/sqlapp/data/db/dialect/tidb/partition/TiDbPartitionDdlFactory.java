/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.tidb.partition;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import dev.sqlapp.data.db.dialect.mysql.partition.MySqlPartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionOperation;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Table;

/** TiDB nontransactional range creation, MAXVALUE reorganization and direct expiry. */
public final class TiDbPartitionDdlFactory extends MySqlPartitionDdlFactory {
	@Override
	public Set<PartitionOperation> supportedOperations() {
		return EnumSet.of(PartitionOperation.CREATE_RANGE, PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS,
				PartitionOperation.DROP_PARTITION);
	}
	@Override
	public boolean finishesPendingDetaches() { return false; }
	@Override
	public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
		return List.of(new SqlOperation("ALTER TABLE " + name(parent) + " ADD PARTITION ("
				+ definition(parent, partition.getName(), bound) + ")", SqlType.ADD_PARTITION, partition));
	}
	@Override
	public List<SqlOperation> splitUnboundedPartition(Table parent, Table partition, PartitionBound bound, String unbounded) {
		return List.of(new SqlOperation("ALTER TABLE " + name(parent) + " REORGANIZE PARTITION " + quote(unbounded)
				+ " INTO (" + definition(parent, partition.getName(), bound) + ", PARTITION " + quote(unbounded)
				+ " VALUES LESS THAN (MAXVALUE))", SqlType.ADD_PARTITION, partition));
	}
	@Override
	public List<SqlOperation> dropPartition(Table parent, Table partition) {
		if (partition == null || partition.getName() == null || partition.getName().isBlank())
			throw new IllegalArgumentException("TiDB partition name is required");
		return List.of(new SqlOperation("ALTER TABLE " + name(parent) + " DROP PARTITION " + quote(partition.getName()),
				SqlType.DROP_PARTITION, partition));
	}
	@Override
	public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
		throw new UnsupportedOperationException("TiDB maintenance does not detach partitions; use DROP_PARTITION");
	}
	@Override
	public List<SqlOperation> archiveTable(Table table, String schema) {
		throw new UnsupportedOperationException("TiDB maintenance does not archive detached partitions");
	}
	@Override
	public List<SqlOperation> dropTable(Table table) {
		throw new UnsupportedOperationException("TiDB maintenance does not drop detached tables");
	}
}
