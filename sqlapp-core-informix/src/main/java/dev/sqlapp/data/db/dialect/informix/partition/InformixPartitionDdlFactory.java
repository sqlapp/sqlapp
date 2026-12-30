/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.informix.partition;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.informix.util.InformixSqlBuilder;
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
import dev.sqlapp.data.schemas.Partition;
import dev.sqlapp.data.schemas.Partitioning;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.util.CommonUtils;

/**
 * Partition maintenance DDL factory for IBM Informix
 * ({@code FRAGMENT BY EXPRESSION}).
 * <ul>
 * <li>Creation:
 * {@code ALTER FRAGMENT ON TABLE parent ADD PARTITION part (predicate) IN dbspace [BEFORE remainder]}</li>
 * <li>Row count guard for {@code REMAINDER}:
 * {@code SELECT (SELECT COUNT(*) FROM (SELECT FIRST limit 1 FROM parent WHERE ...)) FROM sysmaster:sysdual}</li>
 * <li>Detach:
 * {@code ALTER FRAGMENT ON TABLE parent DETACH PARTITION part part}</li>
 * <li>Drop: {@code DROP TABLE target}</li>
 * </ul>
 * Informix DDL runs inside a transaction on transaction-logged databases. When
 * a {@code REMAINDER} fragment exists,
 * {@code ADD PARTITION ... BEFORE remainder} natively moves matching rows out
 * of {@code REMAINDER} into the new fragment. Informix has no metadata-only
 * cross-owner table rename, so {@link PartitionOperation#ARCHIVE_TABLE} is not
 * offered.
 */
public class InformixPartitionDdlFactory implements PartitionDdlFactory {

	/** Partitions of one table above which the plan warns. */
	public static final int MANY_PARTITIONS_WARNING = 1000;

	private final Dialect dialect;

	public InformixPartitionDdlFactory(Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public Integer manyPartitionsWarning() {
		return MANY_PARTITIONS_WARNING;
	}

	@Override
	public Set<PartitionOperation> supportedOperations() {
		return EnumSet.of(PartitionOperation.CREATE_RANGE, PartitionOperation.CREATE_RANGE_UNBOUNDED,
				PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS, PartitionOperation.DETACH,
				PartitionOperation.DROP_TABLE, PartitionOperation.INITIALIZE);
	}

	@Override
	public PartitionKey resolveInitializationKey(Table table, Column column) {
		InformixPartitionKeys.Key key = InformixPartitionKeys.forInitialization(table,
				column == null ? null : column.getName());
		Class<?> valueClass = key.kind() == InformixPartitionKeys.Key.Kind.DATE ? LocalDate.class : LocalDateTime.class;
		return PartitionKey.column(key.columnName(), valueClass);
	}

	@Override
	public List<SqlOperation> initializeTable(Table table, PartitionPolicy policy, PartitionKey partitionKey,
			List<PlannedPartition> initialPartitions) {
		if (initialPartitions == null || initialPartitions.isEmpty()) {
			throw new IllegalArgumentException("At least one initial partition is required for " + table.getName());
		}
		InformixPartitionKeys.Key key = InformixPartitionKeys.forInitialization(table, policy.partitionBy());
		String dbspace = resolveInitDbspace(table, policy);
		InformixSqlBuilder builder = builder();
		builder._add("ALTER FRAGMENT ON TABLE ").name(table, true)._add(" INIT FRAGMENT BY EXPRESSION ");
		for (int i = 0; i < initialPartitions.size(); i++) {
			if (i > 0) {
				builder._add(", ");
			}
			PlannedPartition planned = initialPartitions.get(i);
			builder._add("PARTITION ")._add(quote(planned.name()))._add(" (");
			appendRangePredicate(key, planned.bound(), builder);
			builder._add(") IN ")._add(quote(dbspace));
		}
		return List.of(new SqlOperation(builder.toString(), SqlType.ALTER, table));
	}

	@Override
	public boolean nativeDefaultRowMove() {
		return true;
	}

	/** Informix has no server-side named advisory lock. */
	@Override
	public boolean usesInJvmRunLock() {
		return true;
	}

	@Override
	public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
		InformixPartitionKeys.Key key = recognizeKey(parent, bound);
		String dbspace = resolveDbspace(parent, partition);
		String remainderName = findRemainderName(parent);
		InformixSqlBuilder builder = builder();
		builder._add("ALTER FRAGMENT ON TABLE ").name(parent, true)._add(" ADD PARTITION ")
				._add(quote(partition.getName()))._add(" (");
		appendRangePredicate(key, bound, builder);
		builder._add(") IN ")._add(quote(dbspace));
		if (remainderName != null) {
			builder._add(" BEFORE ")._add(quote(remainderName));
		}
		return List.of(new SqlOperation(builder.toString(), SqlType.ADD_PARTITION, partition));
	}

	@Override
	public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
		if (mode != DetachMode.NORMAL) {
			throw new IllegalArgumentException("Informix DETACH PARTITION supports NORMAL mode only: " + mode);
		}
		Table detached = new Table(partition.getName());
		detached.setSchemaName(
				CommonUtils.isEmpty(partition.getSchemaName()) ? parent.getSchemaName() : partition.getSchemaName());
		InformixSqlBuilder builder = builder();
		builder._add("ALTER FRAGMENT ON TABLE ").name(parent, true)._add(" DETACH PARTITION ")
				._add(quote(partition.getName())).space()._add(quote(detached.getName()));
		return List.of(new SqlOperation(builder.toString(), SqlType.DETACH_PARTITION, parent, detached));
	}

	@Override
	public List<SqlOperation> dropTable(Table table) {
		InformixSqlBuilder builder = builder();
		builder.drop().table().space().name(table, true);
		return List.of(new SqlOperation(builder.toString(), SqlType.DROP, table));
	}

	@Override
	public String countRows(Table table, PartitionKey key, List<PartitionBound> bounds, long limit) {
		if (limit < 1) {
			throw new IllegalArgumentException("The limit must be 1 or more: " + limit);
		}
		if (bounds == null || bounds.isEmpty()) {
			throw new IllegalArgumentException("At least one bound is required");
		}
		if (key == null || key.isExpression() || key.columnName() == null) {
			throw new IllegalArgumentException("Informix row counting requires a single column partition key: " + key);
		}
		InformixPartitionKeys.Key resolvedKey = InformixPartitionKeys.recognize(table);
		InformixSqlBuilder builder = builder();
		builder.select().space();
		for (int i = 0; i < bounds.size(); i++) {
			if (i > 0) {
				builder._add(", ");
			}
			PartitionBound bound = bounds.get(i);
			validateRangeBound(bound);
			builder._add("(SELECT COUNT(*) FROM (SELECT FIRST ")._add(limit)._add(" 1 FROM ").name(table, true)
					._add(" WHERE ");
			appendRangePredicate(resolvedKey, bound, builder);
			builder._add("))");
		}
		builder._add(" FROM sysmaster:sysdual");
		return builder.toString();
	}

	private InformixPartitionKeys.Key recognizeKey(Table parent, PartitionBound bound) {
		validateRangeBound(bound);
		try {
			return InformixPartitionKeys.recognize(parent);
		} catch (PartitionKey.UnsupportedKeyException e) {
			throw new IllegalArgumentException(
					"The partition key of " + parent.getName() + " is not supported: " + e.getMessage(), e);
		}
	}

	private static void validateRangeBound(PartitionBound bound) {
		if (bound == null || bound.type() != PartitionBound.Type.RANGE || bound.lower().size() != 1
				|| bound.upper().size() != 1) {
			throw new IllegalArgumentException("An Informix partition needs a RANGE bound on one key: " + bound);
		}
		PartitionBoundValue lower = bound.lower().get(0);
		PartitionBoundValue upper = bound.upper().get(0);
		if (lower.kind() == PartitionBoundValue.Kind.MINVALUE && upper.kind() == PartitionBoundValue.Kind.MAXVALUE) {
			throw new IllegalArgumentException(
					"An Informix expression fragment needs at least one finite bound: " + bound);
		}
	}

	private void appendRangePredicate(InformixPartitionKeys.Key key, PartitionBound bound, InformixSqlBuilder builder) {
		PartitionBoundValue lower = bound.lower().get(0);
		PartitionBoundValue upper = bound.upper().get(0);
		String col = quote(key.columnName());
		boolean hasLower = lower.kind() != PartitionBoundValue.Kind.MINVALUE;
		boolean hasUpper = upper.kind() != PartitionBoundValue.Kind.MAXVALUE;
		if (hasLower) {
			builder._add(col)._add(" >= ")._add(formatValue(key, lower));
		}
		if (hasLower && hasUpper) {
			builder._add(" AND ");
		}
		if (hasUpper) {
			builder._add(col)._add(" < ")._add(formatValue(key, upper));
		}
	}

	private String formatValue(InformixPartitionKeys.Key key, PartitionBoundValue value) {
		if (value.kind() != PartitionBoundValue.Kind.VALUE) {
			throw new IllegalArgumentException("Unexpected bound value kind: " + value);
		}
		if (value.value() != null) {
			return key.toSql(value.value());
		}
		return "'" + value.literal().replace("'", "''") + "'";
	}

	private static String resolveInitDbspace(Table table, PartitionPolicy policy) {
		if (policy != null && !CommonUtils.isEmpty(policy.fileGroup())) {
			return policy.fileGroup();
		}
		if (table != null && !CommonUtils.isEmpty(table.getTableSpaceName())) {
			return table.getTableSpaceName();
		}
		return "rootdbs";
	}

	private static String resolveDbspace(Table parent, Table partition) {
		if (partition != null && !CommonUtils.isEmpty(partition.getTableSpaceName())) {
			return partition.getTableSpaceName();
		}
		Partitioning partitioning = parent.getPartitioning();
		if (partitioning != null) {
			String fallback = null;
			for (int i = partitioning.getPartitions().size() - 1; i >= 0; i--) {
				Partition existing = partitioning.getPartitions().get(i);
				if (CommonUtils.isEmpty(existing.getTableSpaceName())) {
					continue;
				}
				if (!InformixPartitionKeys.isRemainder(existing)) {
					return existing.getTableSpaceName();
				}
				if (fallback == null) {
					fallback = existing.getTableSpaceName();
				}
			}
			if (fallback != null) {
				return fallback;
			}
		}
		if (!CommonUtils.isEmpty(parent.getTableSpaceName())) {
			return parent.getTableSpaceName();
		}
		throw new IllegalArgumentException(
				"Cannot determine target dbspace for new Informix partition on table: " + parent.getName());
	}

	private static String findRemainderName(Table parent) {
		Partitioning partitioning = parent.getPartitioning();
		if (partitioning == null) {
			return null;
		}
		for (Partition existing : partitioning.getPartitions()) {
			if (InformixPartitionKeys.isRemainder(existing) && !CommonUtils.isEmpty(existing.getName())) {
				return existing.getName();
			}
		}
		return null;
	}

	private InformixSqlBuilder builder() {
		return new InformixSqlBuilder(dialect);
	}

	static String quote(String identifier) {
		return "\"" + identifier.replace("\"", "\"\"") + "\"";
	}
}
