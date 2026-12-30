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
	private final boolean assumeWritesStopped;
	public TiDbPartitionDdlFactory() { this(false); }
	public TiDbPartitionDdlFactory(boolean assumeWritesStopped) { this.assumeWritesStopped = assumeWritesStopped; }
	@Override
	public Set<PartitionOperation> supportedOperations() {
		var operations = EnumSet.of(PartitionOperation.CREATE_RANGE, PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS,
				PartitionOperation.DROP_PARTITION, PartitionOperation.INITIALIZE);
		if (assumeWritesStopped) operations.addAll(EnumSet.of(PartitionOperation.DETACH, PartitionOperation.ARCHIVE_TABLE, PartitionOperation.DROP_TABLE));
		return operations;
	}
	@Override
	public boolean finishesPendingDetaches() { return assumeWritesStopped; }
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
		dev.sqlapp.data.db.dialect.tidb.TiDbWriteQuiescence.require(assumeWritesStopped);
		if (mode == DetachMode.CONCURRENTLY) throw new IllegalArgumentException("TiDB has no concurrent detach");
		String detached = quote(parent.getSchemaName()) + "." + quote(partition.getName());
		return List.of(new SqlOperation(dev.sqlapp.data.db.dialect.tidb.TiDbWriteQuiescence.ASSERTION_SQL
				+ (mode == DetachMode.FINALIZE ? " /* finalize recorded detach */" : ""), SqlType.LOCK),
				new SqlOperation("CREATE TABLE " + detached + " LIKE " + name(parent), SqlType.CREATE),
				new SqlOperation("ALTER TABLE " + detached + " REMOVE PARTITIONING", SqlType.ALTER),
				new SqlOperation("ALTER TABLE " + name(parent) + " EXCHANGE PARTITION " + quote(partition.getName())
						+ " WITH TABLE " + detached, SqlType.ALTER),
				new SqlOperation("ALTER TABLE " + name(parent) + " DROP PARTITION " + quote(partition.getName()), SqlType.DROP_PARTITION));
	}
	@Override
	public List<SqlOperation> archiveTable(Table table, String schema) {
		dev.sqlapp.data.db.dialect.tidb.TiDbWriteQuiescence.require(assumeWritesStopped);
		return List.of(new SqlOperation(dev.sqlapp.data.db.dialect.tidb.TiDbWriteQuiescence.ASSERTION_SQL, SqlType.LOCK),
				new SqlOperation("RENAME TABLE " + name(table) + " TO " + quote(schema) + "." + quote(table.getName()), SqlType.ALTER));
	}
	@Override
	public List<SqlOperation> dropTable(Table table) {
		dev.sqlapp.data.db.dialect.tidb.TiDbWriteQuiescence.require(assumeWritesStopped);
		return List.of(new SqlOperation(dev.sqlapp.data.db.dialect.tidb.TiDbWriteQuiescence.ASSERTION_SQL, SqlType.LOCK),
				new SqlOperation("DROP TABLE " + name(table), SqlType.DROP));
	}
}
