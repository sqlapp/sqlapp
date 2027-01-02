/* Copyright (C) 2026 Tatsuo Satoh <multisqllib@gmail.com> */
package dev.sqlapp.data.db.dialect.saphana.partition;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.dialect.saphana.util.SapHanaSqlBuilder;
import dev.sqlapp.data.db.maintenance.partition.ExistingPartition;
import dev.sqlapp.data.db.maintenance.partition.PartitionBound;
import dev.sqlapp.data.db.maintenance.partition.PartitionBoundValue;
import dev.sqlapp.data.db.maintenance.partition.PartitionDdlFactory;
import dev.sqlapp.data.db.maintenance.partition.PartitionInterval;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionOperation;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.PlannedPartition;
import dev.sqlapp.data.db.sql.SqlOperation;
import dev.sqlapp.data.db.sql.SqlType;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Table;

/**
 * Partition maintenance DDL factory for SAP HANA 2.0.
 * <p>
 * SAP HANA 2.0 RANGE partitions carry explicit half-open bounds
 * ({@code ALTER TABLE schema.table ADD PARTITION 'low' <= VALUES < 'high'}).
 * When a {@code PARTITION OTHERS} (default partition) exists,
 * {@code ADD PARTITION} natively moves matching rows out of {@code OTHERS} into
 * the new partition.
 * </p>
 * <p>
 * SAP HANA 2.0 DDL auto-commits, so creation runs outside a database
 * transaction. SAP HANA 2.0 has no metadata-only {@code DETACH} /
 * {@code EXCHANGE} / {@code SWITCH} partition operation, so an expired partition
 * can only be dropped directly ({@code ALTER TABLE ... DROP PARTITION}). The
 * statement names the bounds: SAP HANA numbers the partitions again after each
 * drop.
 * </p>
 */
public class SapHanaPartitionDdlFactory implements PartitionDdlFactory {

	/** Partitions of one table above which the plan warns. */
	public static final int MANY_PARTITIONS_WARNING = 1000;

	private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT);
	private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss",
			Locale.ROOT);

	private final Dialect dialect;

	public SapHanaPartitionDdlFactory(Dialect dialect) {
		this.dialect = dialect;
	}

	@Override
	public Integer manyPartitionsWarning() {
		return MANY_PARTITIONS_WARNING;
	}

	@Override
	public Set<PartitionOperation> supportedOperations() {
		return EnumSet.of(PartitionOperation.CREATE_RANGE, PartitionOperation.CREATE_RANGE_MOVING_DEFAULT_ROWS,
				PartitionOperation.DROP_PARTITION, PartitionOperation.INITIALIZE,
				PartitionOperation.INITIALIZE_HASH_SUBPARTITION);
	}

	@Override
	public PartitionKey resolveInitializationKey(Table table, Column column) {
		return SapHanaPartitionKeys.forInitialization(table, column == null ? null : column.getName()).toPartitionKey();
	}

	@Override
	public List<SqlOperation> initializeTable(Table table, PartitionPolicy policy, PartitionKey partitionKey,
			List<PlannedPartition> initialPartitions) {
		if (initialPartitions == null || initialPartitions.isEmpty()) {
			throw new IllegalArgumentException("At least one initial partition is required for " + table.getName());
		}
		SapHanaPartitionKeys.Key key = SapHanaPartitionKeys.forInitialization(table, policy.partitionBy());
		SapHanaSqlBuilder builder = builder();
		builder.alter().table().space().name(table, true)._add(" PARTITION BY RANGE (")
				._add(dialect.quote(key.column().getName()))._add(") (");
		for (int i = 0; i < initialPartitions.size(); i++) {
			if (i > 0) {
				builder._add(", ");
			}
			PartitionBound bound = initialPartitions.get(i).bound();
			validateRangeBound(bound);
			String lower = key.toSql(bound.lower().get(0).value());
			String upper = key.toSql(bound.upper().get(0).value());
			if (policy.subpartitionBy() != null) {
				builder._add("(PARTITION ")._add(lower)._add(" <= VALUES < ")._add(upper)
						._add(") SUBPARTITION BY HASH (")._add(dialect.quote(policy.subpartitionBy().column()))
						._add(") PARTITIONS ")._add(policy.subpartitionBy().count());
			} else {
				builder._add("PARTITION ")._add(lower)._add(" <= VALUES < ")._add(upper);
			}
		}
		builder._add(")");
		return List.of(new SqlOperation(builder.toString(), SqlType.ALTER, table));
	}

	@Override
	public Set<PartitionInterval.Unit> supportedIntervalUnits(PartitionKey key) {
		if (key != null && key.kind() == PartitionKey.Kind.COLUMN) {
			return EnumSet.of(PartitionInterval.Unit.DAY, PartitionInterval.Unit.MONTH, PartitionInterval.Unit.YEAR);
		}
		return EnumSet.allOf(PartitionInterval.Unit.class);
	}

	@Override
	public boolean nativeDefaultRowMove() {
		return true;
	}

	@Override
	public boolean isCreateTransactional() {
		return false;
	}

	/** SAP HANA has no server-side named advisory lock. */
	@Override
	public boolean usesInJvmRunLock() {
		return true;
	}

	@Override
	public boolean namesCreatedPartitions() {
		return false;
	}

	@Override
	public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound,
			PartitionPolicy policy) {
		if (policy == null || policy.subpartitionBy() == null) {
			return createPartition(parent, partition, bound);
		}
		validateRangeBound(bound);
		SapHanaPartitionKeys.Key key;
		try {
			key = SapHanaPartitionKeys.recognize(parent, true);
		} catch (PartitionKey.UnsupportedKeyException e) {
			throw new IllegalArgumentException(
					"The partition key of " + parent.getName() + " is not supported: " + e.getMessage(), e);
		}
		String lower = key.toSql(bound.lower().get(0).value());
		String upper = key.toSql(bound.upper().get(0).value());
		String rangeExpr = key.expression() != null ? key.expression() : dialect.quote(key.column().getName());
		SapHanaSqlBuilder builder = builder();
		builder.alter().table().space().name(parent, true)._add(" ADD PARTITION RANGE (")._add(rangeExpr)
				._add(") ((PARTITION ")._add(lower)._add(" <= VALUES < ")._add(upper)
				._add(") SUBPARTITION BY HASH (")._add(dialect.quote(policy.subpartitionBy().column()))
				._add(") PARTITIONS ")._add(policy.subpartitionBy().count())._add(")");
		return List.of(new SqlOperation(builder.toString(), SqlType.ADD_PARTITION, partition));
	}

	@Override
	public List<SqlOperation> createPartition(Table parent, Table partition, PartitionBound bound) {
		validateRangeBound(bound);
		SapHanaPartitionKeys.Key key;
		try {
			key = SapHanaPartitionKeys.recognize(parent, true);
		} catch (PartitionKey.UnsupportedKeyException e) {
			throw new IllegalArgumentException(
					"The partition key of " + parent.getName() + " is not supported: " + e.getMessage(), e);
		}
		String lower = key.toSql(bound.lower().get(0).value());
		String upper = key.toSql(bound.upper().get(0).value());
		SapHanaSqlBuilder builder = builder();
		builder.alter().table().space().name(parent, true)._add(" ADD PARTITION ")._add(lower)._add(" <= VALUES < ")
				._add(upper);
		return List.of(new SqlOperation(builder.toString(), SqlType.ADD_PARTITION, partition));
	}

	/** SAP HANA DDL commits on its own, so a drop runs one statement at a time. */
	@Override
	public boolean requiresNoTransaction(DetachMode mode) {
		return true;
	}

	@Override
	public boolean finishesPendingDetaches() {
		return false;
	}

	@Override
	public List<SqlOperation> dropPartition(Table parent, Table partition) {
		SapHanaPartitionKeys.Key key;
		try {
			key = SapHanaPartitionKeys.recognize(parent, true);
		} catch (PartitionKey.UnsupportedKeyException e) {
			throw new IllegalArgumentException(
					"The partition key of " + parent.getName() + " is not supported: " + e.getMessage(), e);
		}
		PartitionBound bound = new SapHanaPartitionInspector().partitionsOf(parent, List.of()).stream()
				.filter(p -> p.name().equals(partition.getName())).map(ExistingPartition::bound).findFirst()
				.orElseThrow(() -> new IllegalArgumentException(
						"The partition " + partition.getName() + " of " + parent.getName() + " is not found"));
		if (bound.type() != PartitionBound.Type.RANGE
				|| bound.lower().get(0).kind() != PartitionBoundValue.Kind.VALUE
				|| bound.upper().get(0).kind() != PartitionBoundValue.Kind.VALUE) {
			throw new IllegalArgumentException("Only a partition with both bounds can be dropped: " + bound);
		}
		String range = key.toSql(SapHanaPartitionKeys.toDateTime(bound.lower().get(0).literal())) + " <= VALUES < "
				+ key.toSql(SapHanaPartitionKeys.toDateTime(bound.upper().get(0).literal()));
		SapHanaSqlBuilder builder = builder();
		builder.alter().table().space().name(parent, true)._add(" DROP PARTITION ");
		if (parent.getPartitioning().getSubPartitioningType() != null) {
			// subpartitions of a RANGE partition make the table HETEROGENEOUS
			String expression = key.expression() != null ? key.expression() : dialect.quote(key.column().getName());
			builder._add("RANGE (")._add(expression)._add(") (PARTITION ")._add(range)._add(")");
		} else {
			builder._add(range);
		}
		return List.of(new SqlOperation(builder.toString(), SqlType.DROP_PARTITION, partition));
	}

	@Override
	public List<SqlOperation> detachPartition(Table parent, Table partition, DetachMode mode) {
		throw new IllegalArgumentException("SAP HANA 2.0 does not support detaching partitions; use DROP_PARTITION");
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
			throw new IllegalArgumentException("SAP HANA row counting requires a single column partition key: " + key);
		}
		SapHanaSqlBuilder builder = builder();
		builder.select().space();
		for (int i = 0; i < bounds.size(); i++) {
			if (i > 0) {
				builder._add(", ");
			}
			PartitionBound bound = bounds.get(i);
			validateRangeBound(bound);
			String lower = formatQueryLiteral(bound.lower().get(0));
			String upper = formatQueryLiteral(bound.upper().get(0));
			builder._add("(SELECT COUNT(*) FROM (SELECT 1 FROM ").name(table, true)._add(" WHERE ")
					.name(key.columnName())._add(" >= ")._add(lower)._add(" AND ").name(key.columnName())._add(" < ")
					._add(upper)._add(" LIMIT ")._add(limit)._add("))");
		}
		builder._add(" FROM DUMMY");
		return builder.toString();
	}

	private static void validateRangeBound(PartitionBound bound) {
		if (bound == null || bound.type() != PartitionBound.Type.RANGE || bound.lower().size() != 1
				|| bound.upper().size() != 1) {
			throw new IllegalArgumentException("An SAP HANA partition needs a RANGE bound on one key: " + bound);
		}
		PartitionBoundValue lower = bound.lower().get(0);
		PartitionBoundValue upper = bound.upper().get(0);
		if (lower.kind() != PartitionBoundValue.Kind.VALUE || lower.value() == null
				|| upper.kind() != PartitionBoundValue.Kind.VALUE || upper.value() == null) {
			throw new IllegalArgumentException("Both lower and upper bounds must be typed values: " + bound);
		}
	}

	static String formatQueryLiteral(PartitionBoundValue value) {
		Object typed = value.value();
		if (typed instanceof LocalDate date) {
			return "'" + DATE_FORMAT.format(date) + "'";
		}
		if (typed instanceof LocalDateTime dateTime) {
			if (dateTime.toLocalTime().equals(LocalTime.MIDNIGHT)) {
				return "'" + DATE_FORMAT.format(dateTime.toLocalDate()) + "'";
			}
			return "'" + TIMESTAMP_FORMAT.format(dateTime) + "'";
		}
		throw new IllegalArgumentException("Unsupported SAP HANA partition bound value type: "
				+ (typed == null ? "null" : typed.getClass().getName()));
	}

	private SapHanaSqlBuilder builder() {
		return (SapHanaSqlBuilder) dialect.createSqlBuilder();
	}
}
