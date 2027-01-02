package dev.sqlapp.data.db.maintenance.purge;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue.Code;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePlanIssue.Severity;
import dev.sqlapp.data.schemas.CascadeRule;
import dev.sqlapp.data.schemas.Column;
import dev.sqlapp.data.schemas.Deferrability;
import dev.sqlapp.data.schemas.ForeignKeyConstraint;
import dev.sqlapp.data.schemas.Index;
import dev.sqlapp.data.schemas.ReferenceColumn;
import dev.sqlapp.data.schemas.Table;
import dev.sqlapp.data.schemas.UniqueConstraint;

/**
 * Shared, read-only schema planning. Dialect metadata is supplied in bulk; this
 * class issues no queries and assumes no vendor capabilities. Names match the
 * canonical Schema identifiers exactly; dialect readers must resolve any input
 * folding/quoting rules before supplying metadata or policy identifiers.
 */
public final class RowPurgePlanner {

	/** Plans one policy without estimating rows or generating executable SQL. */
	public RowPurgePlan plan(RowPurgePolicy policy, Collection<RowPurgeTableMetadata> metadata, Instant baseTime) {
		return plan(List.of(policy), metadata, baseTime).getFirst();
	}

	/**
	 * Resolves all policies against one metadata set and preserves policy order.
	 */
	public List<RowPurgePlan> plan(List<RowPurgePolicy> policies, Collection<RowPurgeTableMetadata> metadata,
			Instant baseTime) {
		Objects.requireNonNull(baseTime, "baseTime");
		List<RowPurgePolicy> inputs = List.copyOf(policies);
		Map<String, List<RowPurgeTableMetadata>> byName = new HashMap<>();
		for (RowPurgeTableMetadata item : List.copyOf(metadata)) {
			byName.computeIfAbsent(item.table().getName(), ignored -> new ArrayList<>()).add(item);
		}
		Map<String, Long> idCounts = inputs.stream().collect(
				java.util.stream.Collectors.groupingBy(RowPurgePolicy::id, java.util.stream.Collectors.counting()));
		List<RowPurgePlan> plans = new ArrayList<>();
		for (RowPurgePolicy policy : inputs) {
			plans.add(planOne(policy, byName.getOrDefault(policy.tableName(), List.of()), baseTime,
					idCounts.get(policy.id()) > 1));
		}
		Map<DuplicateTarget, Long> duplicates = new HashMap<>();
		for (RowPurgePlan plan : plans) {
			if (plan.target() != null && !plan.hasErrors()) {
				duplicates.merge(new DuplicateTarget(plan), 1L, Long::sum);
			}
		}
		return plans.stream().map(plan -> {
			if (plan.target() == null || plan.hasErrors()
					|| duplicates.getOrDefault(new DuplicateTarget(plan), 0L) < 2) {
				return plan;
			}
			List<RowPurgePlanIssue> issues = new ArrayList<>(plan.issues());
			issues.add(issue(Severity.WARNING, Code.DUPLICATE_TABLE_TARGET,
					"Another policy targets the same resolved table and filters"));
			return new RowPurgePlan(plan.policy(), baseTime, plan.status(), plan.target(), plan.cutoff(),
					plan.filters(), issues);
		}).toList();
	}

	private RowPurgePlan planOne(RowPurgePolicy policy, List<RowPurgeTableMetadata> candidates, Instant now,
			boolean duplicateId) {
		List<RowPurgePlanIssue> issues = new ArrayList<>();
		if (duplicateId) {
			issues.add(issue(Severity.ERROR, Code.DUPLICATE_POLICY_ID, "Duplicate policy id: " + policy.id()));
		}
		List<RowPurgeTableMetadata> matches = candidates.stream().filter(item -> matches(policy, item.table()))
				.toList();
		if (matches.size() != 1) {
			issues.add(issue(Severity.ERROR, matches.isEmpty() ? Code.TABLE_NOT_FOUND : Code.AMBIGUOUS_TABLE,
					"Expected exactly one table for " + policy.tableName() + "; found " + matches.size()));
			return result(policy, now, null, null, List.of(), issues);
		}
		RowPurgeTableMetadata metadata = matches.getFirst();
		Table table = metadata.table();
		issues.addAll(metadata.issues());
		RowPurgeBatchStrategy strategy = metadata.strategy();
		if (metadata.kind() == RowPurgeTableMetadata.Kind.UNSUPPORTED || strategy == null
				|| metadata.kind() == RowPurgeTableMetadata.Kind.PARTITIONED && !strategy.supportsPartitionedTables()) {
			issues.add(issue(Severity.ERROR, Code.UNSUPPORTED, "Table kind or batch strategy is unsupported"));
		}
		if (strategy != null && policy.execution().skipLocked() && !strategy.supportsSkipLocked()) {
			issues.add(issue(Severity.ERROR, Code.UNSUPPORTED_OPTION, "skipLocked is unsupported by " + strategy.id()));
		}
		Column expiry = column(table, policy.column(), issues, false);
		RowPurgeCutoff cutoff = null;
		if (expiry != null) {
			try {
				if (expiry.getDataType() == null) {
					throw new RowPurgeValidationException(Code.UNSUPPORTED_COLUMN_TYPE,
							"Expiry column type is unknown");
				}
				cutoff = RowPurgeCutoff.compute(policy, expiry, now);
			} catch (RowPurgeValidationException e) {
				issues.add(issue(Severity.ERROR, e.code(), e.getMessage()));
			} catch (DateTimeException | ArithmeticException e) {
				issues.add(issue(Severity.ERROR, Code.INVALID_CUTOFF, e.getMessage()));
			}
		}
		List<RowPurgeResolvedFilter> filters = resolveFilters(policy, table, issues);
		List<String> key = strategy != null && strategy.identity() == RowPurgeBatchStrategy.Identity.UNIQUE_KEY
				? uniqueKey(table)
				: List.of();
		if (strategy != null && strategy.identity() == RowPurgeBatchStrategy.Identity.UNIQUE_KEY && key.isEmpty()) {
			issues.add(issue(Severity.ERROR, Code.NO_UNIQUE_KEY,
					"The selected batch strategy requires a non-null unique key"));
		}
		if (expiry != null && !hasRangeIndex(metadata, expiry.getName(), filters)) {
			issues.add(issue(policy.execution().requireIndex() ? Severity.ERROR : Severity.WARNING, Code.MISSING_INDEX,
					"No verified usable index has an expiry-column prefix after equality filters"));
		}
		foreignKeys(policy, metadata, issues);
		for (String trigger : metadata.deleteTriggerNames()) {
			issues.add(issue(Severity.WARNING, Code.DELETE_TRIGGER_PRESENT,
					"DELETE trigger " + trigger + ": side effects are outside direct-row caps"));
		}
		int batchSize = policy.execution().batchSize() != null ? policy.execution().batchSize()
				: metadata.recommendedBatchSize();
		RowPurgePlan.Target target = new RowPurgePlan.Target(table.getCatalogName(), table.getSchemaName(),
				table.getName(), table.getId(), expiry == null ? null : expiry.getName(),
				expiry == null ? null : expiry.getDataType(), strategy == null ? null : strategy.id(), key, batchSize);
		return result(policy, now, target, cutoff, filters, issues);
	}

	private static RowPurgePlan result(RowPurgePolicy policy, Instant now, RowPurgePlan.Target target,
			RowPurgeCutoff cutoff, List<RowPurgeResolvedFilter> filters, List<RowPurgePlanIssue> issues) {
		boolean errors = issues.stream().anyMatch(RowPurgePlanIssue::isError);
		boolean unsupported = issues.stream().anyMatch(i -> i.isError() && (i.code() == Code.UNSUPPORTED
				|| i.code() == Code.UNSUPPORTED_COLUMN_TYPE || i.code() == Code.UNSUPPORTED_OPTION));
		RowPurgePlan.Status status = unsupported ? RowPurgePlan.Status.UNSUPPORTED
				: errors ? RowPurgePlan.Status.VALIDATION_FAILED
						: policy.action() == null ? RowPurgePlan.Status.REPORT_ONLY : RowPurgePlan.Status.CHANGES;
		return new RowPurgePlan(policy, now, status, target, cutoff, filters, issues);
	}

	private static boolean matches(RowPurgePolicy policy, Table table) {
		return (policy.catalogName() == null || Objects.equals(policy.catalogName(), table.getCatalogName()))
				&& (policy.schemaName() == null || Objects.equals(policy.schemaName(), table.getSchemaName()));
	}

	private static Column column(Table table, String name, List<RowPurgePlanIssue> issues, boolean filter) {
		List<Column> matches = table.getColumns().stream().filter(c -> Objects.equals(c.getName(), name)).toList();
		if (matches.size() == 1) {
			return matches.getFirst();
		}
		issues.add(issue(Severity.ERROR,
				filter ? Code.INVALID_FILTER : matches.isEmpty() ? Code.COLUMN_NOT_FOUND : Code.AMBIGUOUS_COLUMN,
				"Expected one column named " + name + "; found " + matches.size()));
		return null;
	}

	private static List<RowPurgeResolvedFilter> resolveFilters(RowPurgePolicy policy, Table table,
			List<RowPurgePlanIssue> issues) {
		List<RowPurgeResolvedFilter> result = new ArrayList<>();
		for (RowPurgeFilter filter : policy.filters()) {
			Column column = column(table, filter.column(), issues, true);
			if (column == null) {
				continue;
			}
			try {
				if (column.getDataType() == null) {
					throw new IllegalArgumentException("Column type is unknown");
				}
				List<Object> converted = new ArrayList<>();
				for (Object raw : filter.values()) {
					Object value = column.getConverter().convertObject(raw);
					if (value == null || !column.getDataType().getDefaultClass().isInstance(value)) {
						throw new IllegalArgumentException("Value does not convert to the column's type");
					}
					converted.add(immutableTemporal(value));
				}
				result.add(new RowPurgeResolvedFilter(column.getName(), column.getDataType(), filter.operator(),
						converted));
			} catch (RuntimeException e) {
				issues.add(issue(Severity.ERROR, Code.INVALID_FILTER,
						"Filter on " + filter.column() + ": " + e.getMessage()));
			}
		}
		return List.copyOf(result);
	}

	private static Object immutableTemporal(Object value) {
		if (value instanceof java.sql.Timestamp timestamp) {
			return timestamp.toLocalDateTime();
		}
		if (value instanceof java.sql.Date date) {
			return date.toLocalDate();
		}
		if (value instanceof java.sql.Time time) {
			return time.toLocalTime();
		}
		if (value instanceof java.util.Date date) {
			return LocalDateTime.ofInstant(date.toInstant(), ZoneId.systemDefault());
		}
		return value;
	}

	private static List<String> uniqueKey(Table table) {
		List<UniqueConstraint> constraints = new ArrayList<>(table.getConstraints().getUniqueConstraints());
		constraints.sort(Comparator.comparing(UniqueConstraint::isPrimaryKey).reversed()
				.thenComparing(UniqueConstraint::getName, Comparator.nullsFirst(Comparator.naturalOrder())));
		for (UniqueConstraint constraint : constraints) {
			if (!Boolean.TRUE.equals(constraint.getEnforced()) || !Boolean.TRUE.equals(constraint.getValidated())
					|| constraint.getDeferrability() != Deferrability.NotDeferrable) {
				continue;
			}
			List<String> names = keyColumns(table, constraint.getColumns(), !constraint.isPrimaryKey());
			if (!names.isEmpty()) {
				return names;
			}
		}
		for (Index index : table.getIndexes().stream()
				.sorted(Comparator.comparing(Index::getName, Comparator.nullsFirst(Comparator.naturalOrder())))
				.toList()) {
			boolean deferredConstraint = constraints.stream()
					.anyMatch(c -> (Objects.equals(c.getIndexName(), index.getName()) || Objects.equals(c.getName(), index.getName()))
							&& (c.getDeferrability() != Deferrability.NotDeferrable
								|| Boolean.FALSE.equals(c.getEnforced()) || Boolean.FALSE.equals(c.getValidated())));
			if (index.isEnabled() && index.isVisible() && index.isUnique() && empty(index.getWhere()) && !deferredConstraint) {
				List<String> names = keyColumns(table, index.getColumns(), true);
				if (!names.isEmpty()) {
					return names;
				}
			}
		}
		return List.of();
	}

	private static List<String> keyColumns(Table table, Collection<ReferenceColumn> columns, boolean requireNotNull) {
		List<String> names = new ArrayList<>();
		for (ReferenceColumn reference : columns) {
			if (!plainColumn(reference)) {
				return List.of();
			}
			Column column = table.getColumns().stream().filter(c -> Objects.equals(c.getName(), reference.getName()))
					.findFirst().orElse(null);
			if (column == null || requireNotNull && !column.isNotNull()) {
				return List.of();
			}
			if (requireNotNull && table.getConstraints().getNotNullConstraints().stream()
					.anyMatch(c -> Objects.equals(c.getColumnName(), column.getName())
							&& (Boolean.FALSE.equals(c.getEnforced()) || Boolean.FALSE.equals(c.getValidated())))) {
				// An unvalidated named NOT NULL still marks the column non-nullable
				// for new writes, but existing NULLs cannot identify deletion targets.
				return List.of();
			}
			names.add(column.getName());
		}
		return List.copyOf(names);
	}

	private static boolean hasRangeIndex(RowPurgeTableMetadata metadata, String expiry,
			List<RowPurgeResolvedFilter> filters) {
		Set<String> equalities = new HashSet<>();
		filters.stream().filter(f -> f.operator() == RowPurgeFilter.Operator.EQUALS)
				.forEach(f -> equalities.add(f.column()));
		for (Index index : metadata.table().getIndexes()) {
			if (!index.isEnabled() || !index.isVisible() || !empty(index.getWhere())
					|| !metadata.rangeIndexNames().contains(index.getName())) {
				continue;
			}
			for (ReferenceColumn column : index.getColumns()) {
				if (!plainColumn(column)) {
					break;
				}
				if (Objects.equals(expiry, column.getName())) {
					return true;
				}
				if (!equalities.contains(column.getName())) {
					break;
				}
			}
		}
		return false;
	}

	private static boolean plainColumn(ReferenceColumn column) {
		return empty(column.getExpression()) && !column.isIncludedColumn() && column.getLength() == null;
	}

	private static boolean empty(String value) {
		return value == null || value.isBlank();
	}

	private static void foreignKeys(RowPurgePolicy policy, RowPurgeTableMetadata metadata,
			List<RowPurgePlanIssue> issues) {
		for (ForeignKeyConstraint fk : metadata.incomingForeignKeys()) {
			String description = "Incoming FK " + fk.getName() + " from " + fk.getCatalogName() + "."
					+ fk.getSchemaName() + "." + fk.getTableName();
			if (policy.execution().foreignKeyPolicy() == ForeignKeyPolicy.DENY) {
				issues.add(issue(Severity.ERROR, Code.REFERENCED_BY_FOREIGN_KEY, description));
			} else if (fk.getDeleteRule() == null) {
				issues.add(
						issue(Severity.ERROR, Code.FOREIGN_KEY_RULE_UNKNOWN, description + ": DELETE rule is unknown"));
			} else if (policy.execution().foreignKeyPolicy() == ForeignKeyPolicy.ALLOW_RESTRICT
					&& fk.getDeleteRule() != CascadeRule.None && fk.getDeleteRule() != CascadeRule.Restrict) {
				issues.add(issue(Severity.ERROR, Code.FOREIGN_KEY_CASCADE_DISALLOWED, description));
			} else {
				issues.add(issue(Severity.WARNING, Code.FOREIGN_KEY_PRESENT,
						description + ": restrictions may fail a batch; indirect changes are outside direct-row caps"));
			}
		}
	}

	private static RowPurgePlanIssue issue(Severity severity, Code code, String message) {
		return new RowPurgePlanIssue(severity, code, message == null ? code.name() : message);
	}

	private record DuplicateTarget(String catalog, String schema, String table, Set<RowPurgeResolvedFilter> filters) {
		DuplicateTarget(RowPurgePlan plan) {
			this(plan.target().catalogName(), plan.target().schemaName(), plan.target().tableName(),
					new HashSet<>(plan.filters()));
		}
	}
}
