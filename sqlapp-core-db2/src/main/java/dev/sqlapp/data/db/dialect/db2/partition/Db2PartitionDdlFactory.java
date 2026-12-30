/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.db2.partition;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.db2.util.Db2SqlBuilder;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionBoundValue;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionOperation;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.PlannedPartition;
import dev.sqlapp.data.db.sql.SqlFactoryRegistry;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.PartitioningType;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * Partition maintenance DDL factory for IBM Db2 LUW 11.5 and 12.1.
 * <ul>
 * <li>Creation:
 * {@code ALTER TABLE parent ADD PARTITION part STARTING FROM (low) INCLUSIVE ENDING AT (high) EXCLUSIVE}</li>
 * <li>Attach:
 * {@code ALTER TABLE parent ATTACH PARTITION part STARTING FROM ... ENDING AT ... FROM source}
 * followed by {@code SET INTEGRITY FOR parent IMMEDIATE CHECKED}</li>
 * <li>Detach: {@code ALTER TABLE parent DETACH PARTITION part INTO target}</li>
 * <li>Drop: {@code DROP TABLE target}</li>
 * </ul>
 * Both {@code ADD PARTITION} and {@code DETACH PARTITION ... INTO ...} run
 * inside a normal Db2 transaction. Db2 LUW has no cross-schema table rename, so
 * {@link PartitionOperation#ARCHIVE_TABLE} is not offered.
 */
public class Db2PartitionDdlFactory implements PartitionDdlFactory {

	/** Partitions of one table above which the plan warns. */
	public static final int MANY_PARTITIONS_WARNING = 1000;

	private final Dialect dialect;

	public Db2PartitionDdlFactory(Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public Integer manyPartitionsWarning() {
		return MANY_PARTITIONS_WARNING;
	}

	@Override
	public Set<PartitionOperation> supportedOperations() {
		return EnumSet.of(PartitionOperation.CREATE_RANGE, PartitionOperation.CREATE_RANGE_UNBOUNDED,
				PartitionOperation.DETACH, PartitionOperation.DROP_TABLE, PartitionOperation.INITIALIZE);
	}

	@Override
	public PartitionKey resolveInitializationKey(Table table, Column column) {
		Db2PartitionKeys.Key key = Db2PartitionKeys.forInitialization(table, column == null ? null : column.getName());
		Class<?> valueClass = key.kind() == Db2PartitionKeys.Key.Kind.DATE ? LocalDate.class : LocalDateTime.class;
		return PartitionKey.column(key.columnName(), valueClass);
	}

	@Override
	public List<SqlOperation> initializeTable(Table table, PartitionPolicy policy, PartitionKey partitionKey,
			List<PlannedPartition> initialPartitions) {
		if (initialPartitions == null || initialPartitions.isEmpty()) {
			throw new IllegalArgumentException("At least one initial partition is required for " + table.getName());
		}
		Db2PartitionKeys.Key key = Db2PartitionKeys.forInitialization(table, policy.partitionBy());
		String tmpName = table.getName() + "_sqlapp_init_tmp";
		Table tmpTable = table.clone();
		tmpTable.setName(tmpName);
		List<Index> standaloneIndexes = new ArrayList<>();
		for (Index idx : table.getIndexes()) {
			standaloneIndexes.add(idx);
		}
		tmpTable.getIndexes().clear();

		Partitioning partitioning = new Partitioning();
		partitioning.setPartitioningType(PartitioningType.Range);
		partitioning.getPartitioningColumns().add(key.columnName());
		for (PlannedPartition planned : initialPartitions) {
			PartitionBound bound = planned.bound();
			Partition part = new Partition(planned.name());
			PartitionBoundValue low = bound.lower().get(0);
			PartitionBoundValue high = bound.upper().get(0);
			part.setLowValue(low.kind() == PartitionBoundValue.Kind.MINVALUE ? "MINVALUE" : key.toSql(low.value()));
			part.setLowValueInclusive(true);
			part.setHighValue(high.kind() == PartitionBoundValue.Kind.MAXVALUE ? "MAXVALUE" : key.toSql(high.value()));
			part.setHighValueInclusive(false);
			partitioning.getPartitions().add(part);
		}
		tmpTable.setPartitioning(partitioning);

		SqlFactoryRegistry registry = dialect.createSqlFactoryRegistry();
		registry.getOptions().setDecorateSchemaName(true);
		List<SqlOperation> ops = new ArrayList<>();
		ops.addAll(registry.createSql(tmpTable, SqlType.CREATE));

		Db2SqlBuilder drop = builder();
		drop.drop().table().space().name(table, true);
		ops.add(new SqlOperation(drop.toString(), SqlType.DROP, table));

		Db2SqlBuilder rename = builder();
		rename._add("RENAME TABLE ").name(tmpTable, true)._add(" TO ")._add(quote(table.getName()));
		ops.add(new SqlOperation(rename.toString(), SqlType.ALTER, table));

		for (Index idx : standaloneIndexes) {
			ops.addAll(registry.createSql(idx, SqlType.CREATE));
		}
		return ops;
	}

	@Override
	public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
		Db2PartitionKeys.Key key = recognizeKey(parent, bound);
		Db2SqlBuilder builder = builder();
		builder.alter().table().space().name(parent, true)._add(" ADD PARTITION ")._add(quote(partition.getName()))
				.space();
		appendRangeBound(key, bound, builder);
		return List.of(new SqlOperation(builder.toString(), SqlType.ADD_PARTITION, partition));
	}

	/**
	 * Creates the native Db2 {@code ATTACH PARTITION} SQL to attach an existing
	 * standalone table as a partition of {@code parent}, followed by
	 * {@code SET INTEGRITY ... IMMEDIATE CHECKED} to bring the partition online.
	 *
	 * @param parent        partitioned parent table
	 * @param sourceTable   standalone source table to attach
	 * @param partitionName name of the new partition on {@code parent}
	 * @param bound         half-open RANGE bound of the new partition
	 * @return SQL operations ({@code ATTACH_PARTITION} and {@code ALTER})
	 */
	public List<SqlOperation> attachPartition(Table parent, Table sourceTable, String partitionName,
			PartitionBound bound) {
		Db2PartitionKeys.Key key = recognizeKey(parent, bound);
		if (sourceTable == null || CommonUtils.isEmpty(sourceTable.getName())) {
			throw new IllegalArgumentException("Source table is required for ATTACH PARTITION");
		}
		if (CommonUtils.isEmpty(partitionName)) {
			throw new IllegalArgumentException("Partition name is required for ATTACH PARTITION");
		}
		Db2SqlBuilder attach = builder();
		attach.alter().table().space().name(parent, true)._add(" ATTACH PARTITION ")._add(quote(partitionName)).space();
		appendRangeBound(key, bound, attach);
		attach._add(" FROM ").name(sourceTable, true);

		Db2SqlBuilder integrity = builder();
		integrity._add("SET INTEGRITY FOR ").name(parent, true)._add(" IMMEDIATE CHECKED");
		return List.of(new SqlOperation(attach.toString(), SqlType.ATTACH_PARTITION, parent, sourceTable),
				new SqlOperation(integrity.toString(), SqlType.ALTER, parent));
	}

	@Override
	public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
		if (mode != DetachMode.NORMAL) {
			throw new IllegalArgumentException("Db2 DETACH PARTITION supports NORMAL mode only: " + mode);
		}
		Table detached = new Table(partition.getName());
		detached.setSchemaName(
				CommonUtils.isEmpty(partition.getSchemaName()) ? parent.getSchemaName() : partition.getSchemaName());
		Db2SqlBuilder builder = builder();
		builder.alter().table().space().name(parent, true)._add(" DETACH PARTITION ")._add(quote(partition.getName()))
				._add(" INTO ").name(detached, true);
		return List.of(new SqlOperation(builder.toString(), SqlType.DETACH_PARTITION, parent, detached));
	}

	@Override
	public List<SqlOperation> dropTable(Table table) {
		Db2SqlBuilder builder = builder();
		builder.drop().table().space().name(table, true);
		return List.of(new SqlOperation(builder.toString(), SqlType.DROP, table));
	}

	private Db2PartitionKeys.Key recognizeKey(Table parent, PartitionBound bound) {
		if (bound == null || bound.type() != PartitionBound.Type.RANGE || bound.lower().size() != 1
				|| bound.upper().size() != 1) {
			throw new IllegalArgumentException("A Db2 partition needs a RANGE bound on one key: " + bound);
		}
		try {
			return Db2PartitionKeys.recognize(parent);
		} catch (PartitionKey.UnsupportedKeyException e) {
			throw new IllegalArgumentException(
					"The partition key of " + parent.getName() + " is not supported: " + e.getMessage(), e);
		}
	}

	private void appendRangeBound(Db2PartitionKeys.Key key, PartitionBound bound, Db2SqlBuilder builder) {
		PartitionBoundValue lower = bound.lower().get(0);
		PartitionBoundValue upper = bound.upper().get(0);
		builder._add("STARTING FROM (");
		if (lower.kind() == PartitionBoundValue.Kind.MINVALUE) {
			builder._add("MINVALUE)");
		} else {
			builder._add(formatValue(key, lower))._add(") INCLUSIVE");
		}
		builder._add(" ENDING AT (");
		if (upper.kind() == PartitionBoundValue.Kind.MAXVALUE) {
			builder._add("MAXVALUE)");
		} else {
			builder._add(formatValue(key, upper))._add(") EXCLUSIVE");
		}
	}

	private String formatValue(Db2PartitionKeys.Key key, PartitionBoundValue value) {
		if (value.kind() != PartitionBoundValue.Kind.VALUE) {
			throw new IllegalArgumentException("Unexpected bound value kind: " + value);
		}
		if (value.value() != null) {
			return key.toSql(value.value());
		}
		return "'" + value.literal().replace("'", "''") + "'";
	}

	private Db2SqlBuilder builder() {
		return new Db2SqlBuilder(dialect);
	}

	static String quote(String identifier) {
		return "\"" + identifier.replace("\"", "\"\"") + "\"";
	}
}
