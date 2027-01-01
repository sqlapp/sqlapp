/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.mysql.partition;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionBoundValue;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionOperation;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.PlannedPartition;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/**
 * The SQL of partition maintenance on MySQL 8.0 and later. A RANGE partition
 * has only an upper bound, so partitions are added above the highest bound, and
 * a partition up to {@code MAXVALUE} is split. Each statement commits on its
 * own. See {@code docs/development/partition-mysql.md}.
 */
public class MySqlPartitionDdlFactory implements PartitionDdlFactory {

	/** Partitions of one table above which the plan warns. */
	public static final int MANY_PARTITIONS_WARNING = 1000;

	/** Hard limit on total partitions + subpartitions per table in MySQL / MariaDB. */
	public static final int MAX_TOTAL_PARTITIONS = 8192;

	@Override
	public Integer manyPartitionsWarning() {
		return MANY_PARTITIONS_WARNING;
	}

	@Override
	public Integer maxTotalPartitions() {
		return MAX_TOTAL_PARTITIONS;
	}

	@Override
	public Set<PartitionOperation> supportedOperations() {
		return EnumSet.of(PartitionOperation.CREATE_RANGE, PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS,
				PartitionOperation.DETACH, PartitionOperation.DROP_PARTITION, PartitionOperation.ARCHIVE_TABLE,
				PartitionOperation.DROP_TABLE, PartitionOperation.INITIALIZE,
				PartitionOperation.INITIALIZE_HASH_SUBPARTITION);
	}

	@Override
	public PartitionKey resolveInitializationKey(Table table, Column column) {
		MySqlPartitionKeys.Key key = MySqlPartitionKeys.forInitialization(column);
		return key == null ? null : key.toPartitionKey();
	}

	@Override
	public List<SqlOperation> initializeTable(Table table, PartitionPolicy policy, PartitionKey key,
			List<PlannedPartition> initialPartitions) {
		Column col = findColumn(table, policy.partitionBy());
		MySqlPartitionKeys.Key mysqlKey = MySqlPartitionKeys.forInitialization(col);
		if (mysqlKey == null) {
			throw new IllegalArgumentException(
					"Unsupported partitionBy column for MySQL/MariaDB initialization: " + policy.partitionBy());
		}
		StringBuilder sql = new StringBuilder("ALTER TABLE ").append(name(table));
		if (mysqlKey.function() == MySqlPartitionKeys.Function.UNIX_TIMESTAMP) {
			sql.append(" PARTITION BY RANGE (UNIX_TIMESTAMP(").append(quote(col.getName())).append("))");
		} else {
			sql.append(" PARTITION BY RANGE COLUMNS (").append(quote(col.getName())).append(")");
		}
		if (policy.subpartitionBy() != null) {
			Column subCol = findColumn(table, policy.subpartitionBy().column());
			MySqlPartitionKeys.SubpartitionMethod method = MySqlPartitionKeys.resolveSubpartitionMethod(subCol);
			if (method == null) {
				throw new IllegalArgumentException(
						"Unsupported subpartitionBy column for MySQL/MariaDB initialization: "
								+ policy.subpartitionBy().column());
			}
			sql.append(" SUBPARTITION BY ").append(method.name()).append(" (").append(quote(subCol.getName()))
					.append(") SUBPARTITIONS ").append(policy.subpartitionBy().count());
		}
		sql.append(" (");
		for (int i = 0; i < initialPartitions.size(); i++) {
			if (i > 0) {
				sql.append(", ");
			}
			PlannedPartition p = initialPartitions.get(i);
			PartitionBoundValue upper = p.bound().upper().get(0);
			sql.append("PARTITION ").append(quote(p.name())).append(" VALUES LESS THAN (")
					.append(mysqlKey.toSql(upper.value())).append(")");
		}
		sql.append(")");
		return List.of(new SqlOperation(sql.toString(), SqlType.ALTER, table));
	}

	/**
	 * Every statement of a detach commits on its own, so a detach runs one
	 * statement at a time under the session lock, and an interrupted one is
	 * finished from the run records ({@link DetachMode#FINALIZE}).
	 */
	@Override
	public boolean requiresNoTransaction(DetachMode mode) {
		return true;
	}

	@Override
	public boolean finishesPendingDetaches() {
		return true;
	}

	@Override
	public boolean upperBoundsOnly() {
		return true;
	}

	@Override
	public boolean isCreateTransactional() {
		return false;
	}

	/**
	 * {@code ALTER TABLE ... ALGORITHM=INPLACE, LOCK=NONE, ADD PARTITION}: writes
	 * go on while the partition is added.
	 */
	@Override
	public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
		String sql = "ALTER TABLE " + name(parent) + " ALGORITHM=INPLACE, LOCK=NONE, ADD PARTITION ("
				+ definition(parent, partition.getName(), bound) + ")";
		return List.of(new SqlOperation(sql, SqlType.ADD_PARTITION, partition));
	}

	/**
	 * {@code REORGANIZE PARTITION} of the partition up to {@code MAXVALUE} into the
	 * new partition and itself. It copies every row of that partition and needs
	 * {@code LOCK=SHARED}: writes wait while it runs.
	 */
	@Override
	public List<SqlOperation> splitUnboundedPartition(Table parent, Table partition, PartitionBound bound,
			String unbounded) {
		String sql = "ALTER TABLE " + name(parent) + " LOCK=SHARED, REORGANIZE PARTITION " + quote(unbounded)
				+ " INTO (" + definition(parent, partition.getName(), bound) + ", PARTITION " + quote(unbounded)
				+ " VALUES LESS THAN (MAXVALUE))";
		return List.of(new SqlOperation(sql, SqlType.ADD_PARTITION, partition));
	}

	@Override
	public String countUnboundedRows(Table parent, String unbounded, long limit) {
		if (limit < 1) {
			throw new IllegalArgumentException("The limit must be 1 or more: " + limit);
		}
		return "SELECT COUNT(*) FROM (SELECT 1 FROM " + name(parent) + " PARTITION (" + quote(unbounded) + ") LIMIT "
				+ limit + ") rows_of_partition";
	}

	/**
	 * MySQL has no {@code DETACH PARTITION}. The rows of the partition are
	 * exchanged into a new empty table with the name of the partition, in the
	 * database of the table, and the empty partition is dropped:
	 * <ol>
	 * <li>{@code CREATE TABLE db.p LIKE db.t}</li>
	 * <li>{@code ALTER TABLE db.p REMOVE PARTITIONING}</li>
	 * <li>{@code LOCK TABLES db.t WRITE, db.p WRITE}: no other session writes to
	 * either until the partition is dropped</li>
	 * <li>{@code ALTER TABLE db.t EXCHANGE PARTITION p WITH TABLE db.p}</li>
	 * <li>{@code ALTER TABLE db.t DROP PARTITION p}</li>
	 * <li>{@code UNLOCK TABLES}</li>
	 * </ol>
	 * {@link DetachMode#FINALIZE} gives the same statements; the apply runs the
	 * ones that an interrupted run did not finish, checking the tables between them
	 * ({@code MySqlPartitionApplySupport#executeDetach}).
	 */
	@Override
	public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
		if (mode == DetachMode.CONCURRENTLY) {
			throw new IllegalArgumentException("MySQL has no concurrent detach");
		}
		String table = name(parent);
		String detached = quote(parent.getSchemaName()) + "." + quote(partition.getName());
		return List.of(new SqlOperation("CREATE TABLE " + detached + " LIKE " + table, SqlType.CREATE),
				new SqlOperation("ALTER TABLE " + detached + " REMOVE PARTITIONING", SqlType.ALTER),
				new SqlOperation("LOCK TABLES " + table + " WRITE, " + detached + " WRITE", SqlType.LOCK),
				new SqlOperation("ALTER TABLE " + table + " EXCHANGE PARTITION " + quote(partition.getName())
						+ " WITH TABLE " + detached, SqlType.ALTER),
				new SqlOperation("ALTER TABLE " + table + " DROP PARTITION " + quote(partition.getName()),
						SqlType.DROP_PARTITION),
				new SqlOperation("UNLOCK TABLES", SqlType.LOCK));
	}

	@Override
	public List<SqlOperation> dropPartition(Table parent, Table partition) {
		if (partition == null || partition.getName() == null || partition.getName().isBlank()) {
			throw new IllegalArgumentException("MySQL/MariaDB partition name is required");
		}
		String sql = "ALTER TABLE " + name(parent) + " DROP PARTITION " + quote(partition.getName());
		return List.of(new SqlOperation(sql, SqlType.DROP_PARTITION, partition));
	}

	/** {@code RENAME TABLE} to the archive database; the table id stays. */
	@Override
	public List<SqlOperation> archiveTable(Table table, String schemaName) {
		return List.of(new SqlOperation(
				"RENAME TABLE " + name(table) + " TO " + quote(schemaName) + "." + quote(table.getName()),
				SqlType.ALTER));
	}

	/**
	 * {@code DROP TABLE}. MySQL ignores {@code RESTRICT}; a table that another
	 * table refers to with a foreign key is not dropped, and the apply checks views
	 * before ({@code MySqlPartitionApplySupport#checkRetirePermissions}).
	 */
	@Override
	public List<SqlOperation> dropTable(Table table) {
		return List.of(new SqlOperation("DROP TABLE " + name(table), SqlType.DROP));
	}

	protected static String definition(Table parent, String name, PartitionBound bound) {
		if (bound.type() != PartitionBound.Type.RANGE || bound.upper().size() != 1) {
			throw new IllegalArgumentException("A MySQL partition needs a RANGE bound on one key: " + bound);
		}
		PartitionBoundValue upper = bound.upper().get(0);
		if (upper.kind() != PartitionBoundValue.Kind.VALUE || upper.value() == null) {
			throw new IllegalArgumentException("The upper bound must be a typed value: " + bound);
		}
		MySqlPartitionKeys.Key key;
		try {
			key = MySqlPartitionKeys.recognize(parent, true);
		} catch (dev.sqlapp.data.db.maintenance.partition.PartitionKey.UnsupportedKeyException e) {
			throw new IllegalArgumentException(
					"The partition key of " + parent.getName() + " is not supported: " + e.getMessage(), e);
		}
		return "PARTITION " + quote(name) + " VALUES LESS THAN (" + key.toSql(upper.value()) + ")";
	}

	protected static String name(Table table) {
		return table.getSchemaName() == null ? quote(table.getName())
				: quote(table.getSchemaName()) + "." + quote(table.getName());
	}

	private static Column findColumn(Table table, String name) {
		Column col = table.getColumns().get(name);
		if (col != null) {
			return col;
		}
		for (Column candidate : table.getColumns()) {
			if (candidate.getName() != null && candidate.getName().equalsIgnoreCase(name)) {
				return candidate;
			}
		}
		return null;
	}

	protected static String quote(String identifier) {
		return "`" + identifier.replace("`", "``") + "`";
	}
}
