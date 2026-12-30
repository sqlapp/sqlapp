package dev.sqlapp.data.db.maintenance.partition;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue.Code;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanIssue.Severity;
import dev.sqlapp.data.schemas.Catalog;
import dev.sqlapp.data.schemas.Schema;
import dev.sqlapp.data.schemas.Table;

/**
 * Entry point of partition maintenance. {@link #plan} only reads the catalog
 * given; it applies nothing.
 */
public final class PartitionMaintenance {

	private PartitionMaintenance() {
	}

	/**
	 * Plans every policy for one base time.
	 *
	 * @param catalog  tables read from the database, with their partitions
	 * @param policies policies
	 * @param options  options
	 * @return the result of each policy
	 */
	public static PartitionMaintenanceResult plan(Catalog catalog, List<PartitionPolicy> policies,
			PartitionPlanOptions options) {
		Objects.requireNonNull(catalog, "catalog");
		Objects.requireNonNull(policies, "policies");
		PartitionPlanOptions resolved = options == null ? PartitionPlanOptions.defaults() : options;
		Instant baseTime = resolved.baseTime() != null ? resolved.baseTime() : Instant.now();
		Dialect dialect = resolved.dialect() != null ? resolved.dialect() : catalog.getDialect();
		PartitionEnvironment environment = resolved.environment() != null ? resolved.environment()
				: PartitionEnvironment.UNKNOWN;
		PartitionDdlFactory ddlFactory = dialect == null ? null : dialect.createPartitionDdlFactory();
		PartitionInspector inspector = dialect == null ? null : dialect.createPartitionInspector();
		List<Table> allTables = new ArrayList<>();
		for (Schema schema : catalog.getSchemas()) {
			allTables.addAll(schema.getTables());
		}
		Map<String, Integer> ids = new HashMap<>();
		policies.forEach(p -> ids.merge(p.id(), 1, Integer::sum));
		List<Table> resolvedTables = new ArrayList<>();
		List<List<PartitionPlanIssue>> resolveIssues = new ArrayList<>();
		for (PartitionPolicy policy : policies) {
			List<PartitionPlanIssue> issues = new ArrayList<>();
			if (ids.get(policy.id()) > 1) {
				issues.add(error(Code.DUPLICATE_POLICY_ID, "Another policy has the id " + policy.id()));
			}
			resolvedTables.add(resolve(catalog, policy, issues));
			resolveIssues.add(issues);
		}
		Map<Table, Integer> tableUse = new IdentityHashMap<>();
		resolvedTables.stream().filter(Objects::nonNull).forEach(t -> tableUse.merge(t, 1, Integer::sum));
		PartitionPlanner planner = new PartitionPlanner();
		String product = describe(dialect, environment);
		List<PartitionPolicyResult> results = new ArrayList<>();
		for (int i = 0; i < policies.size(); i++) {
			PartitionPolicy policy = policies.get(i);
			Table table = resolvedTables.get(i);
			List<PartitionPlanIssue> issues = resolveIssues.get(i);
			String policyFingerprint = policyFingerprint(policy);
			if (table != null && tableUse.get(table) > 1) {
				issues.add(error(Code.DUPLICATE_POLICY_TABLE,
						"Another policy is for the table " + qualified(table.getSchemaName(), table.getName())));
			}
			if (table == null || !issues.isEmpty()) {
				results.add(new PartitionPolicyResult(policy, PartitionPolicyResult.Status.VALIDATION_FAILED,
						table == null ? null : table.getSchemaName(), table == null ? null : table.getName(), null,
						issues, policyFingerprint, null, null));
				continue;
			}
			if (inspector == null) {
				issues.add(error(Code.UNSUPPORTED_OPERATION, "Partition maintenance is not supported for " + product));
				results.add(new PartitionPolicyResult(policy, PartitionPolicyResult.Status.UNSUPPORTED,
						table.getSchemaName(), table.getName(), null, issues, policyFingerprint, null, null));
				continue;
			}
			boolean initializing = table.getPartitioning() == null && policy.partitionBy() != null;
			if (!initializing) {
				List<PartitionPlanIssue> tableIssues = inspector.validateTable(table, allTables);
				if (tableIssues.stream().anyMatch(PartitionPlanIssue::isError)) {
					issues.addAll(tableIssues);
					results.add(new PartitionPolicyResult(policy, PartitionPolicyResult.Status.UNSUPPORTED,
							table.getSchemaName(), table.getName(), null, issues, policyFingerprint, null, null));
					continue;
				}
				issues.addAll(tableIssues);
			}
			List<ExistingPartition> partitions = initializing ? List.of() : inspector.partitionsOf(table, allTables);
			String schemaName = policy.schemaName() != null ? policy.schemaName() : table.getSchemaName();
			Schema schema = schemaName == null ? null : catalog.getSchemas().get(schemaName);
			List<String> otherNames = new ArrayList<>();
			if (schema != null) {
				schema.getTables().forEach(t -> otherNames.add(t.getName()));
			}
			List<PartitionPlanIssue> expiryIssues;
			if (policy.expiry() != null && policy.subpartitionBy() != null) {
				expiryIssues = List.of(error(Code.UNSUPPORTED_OPERATION,
						"Expiry is not supported on subpartitioned tables; remove expiry from the policy "
								+ policy.id()));
			} else if (policy.expiry() != null && !initializing) {
				expiryIssues = inspector.validateExpiry(table, policy, allTables);
			} else {
				expiryIssues = List.of();
			}
			boolean autoPartitioned = !initializing && inspector.isAutoPartitioned(table);
			PartitionPolicy effectivePolicy = expiryIssues.stream().anyMatch(PartitionPlanIssue::isError)
					? new PartitionPolicy(policy.id(), policy.schemaName(), policy.tableName(), policy.interval(),
							policy.timeZone(), policy.ahead(), policy.retention(), policy.nameTemplate(), null,
							policy.defaultPartition(), policy.maxPartitions(), policy.fileGroup(),
							policy.aheadExplicit(), policy.nameTemplateExplicit(), policy.partitionBy(), policy.start(),
							policy.subpartitionBy())
					: policy;
			PartitionPlan plan = planner.plan(effectivePolicy, table, partitions, otherNames, ddlFactory,
					environment.identifierLimit(), baseTime, resolved.defaultRows(), resolved.keys(), autoPartitioned,
					inspector.partitionExpression(table), inspector, allTables, resolved.emptyChecker(),
					resolved.blockerChecker());
			List<PartitionPlanIssue> planIssues = new ArrayList<>(issues);
			planIssues.addAll(plan.issues());
			issues.addAll(expiryIssues);
			issues.addAll(plan.issues());
			if (environment.inJvmRunLock() && (ddlFactory == null || !ddlFactory.usesInJvmRunLock())) {
				// the dialect prefers a database-side lock, which this connection cannot use
				issues.add(new PartitionPlanIssue(Severity.WARNING, Code.IN_JVM_RUN_LOCK, null, null,
						"The database-side run lock of " + product + " is not available to this user; sqlapp uses an "
								+ "in-JVM cooperative lock, so concurrent sqlapp processes on the same table are not "
								+ "excluded by the database."));
			}
			String moveTargetFp = policy.expiry() != null && policy.expiry().action() == PartitionExpiry.Action.MOVE
					? inspector.moveTargetFingerprint(table, policy, allTables)
					: null;
			String stateFingerprint = stateFingerprint(environment, dialect, table, plan, partitions, autoPartitioned,
					moveTargetFp);
			String planId = PartitionPlanner.sha256(policyFingerprint + '\n' + stateFingerprint + '\n' + baseTime + '\n'
					+ plan.currentPeriodStart() + '\n' + periods(plan));
			results.add(new PartitionPolicyResult(policy, status(plan, planIssues, expiryIssues), table.getSchemaName(),
					table.getName(), plan, issues, policyFingerprint, stateFingerprint, planId));
		}
		return new PartitionMaintenanceResult(baseTime, environment, results);
	}

	private static Table resolve(Catalog catalog, PartitionPolicy policy, List<PartitionPlanIssue> issues) {
		if (policy.schemaName() != null) {
			Schema schema = catalog.getSchemas().get(policy.schemaName());
			Table table = schema == null ? null : schema.getTables().get(policy.tableName());
			if (table == null) {
				issues.add(error(Code.TABLE_NOT_FOUND,
						"Table not found: " + qualified(policy.schemaName(), policy.tableName())));
			}
			return table;
		}
		List<Table> found = new ArrayList<>();
		for (Schema schema : catalog.getSchemas()) {
			Table table = schema.getTables().get(policy.tableName());
			if (table != null) {
				found.add(table);
			}
		}
		if (found.isEmpty()) {
			issues.add(error(Code.TABLE_NOT_FOUND, "Table not found: " + policy.tableName()));
			return null;
		}
		if (found.size() > 1) {
			issues.add(error(Code.AMBIGUOUS_TABLE, "Table " + policy.tableName() + " is in more than one schema: "
					+ found.stream().map(Table::getSchemaName).toList()));
			return null;
		}
		return found.getFirst();
	}

	private static PartitionPolicyResult.Status status(PartitionPlan plan, List<PartitionPlanIssue> planIssues,
			List<PartitionPlanIssue> expiryIssues) {
		PartitionPolicyResult.Status planError = errorStatus(planIssues);
		if (planError != null) {
			return planError;
		}
		if (plan.initialization() != null || !plan.creates().isEmpty()) {
			return PartitionPolicyResult.Status.CHANGES;
		}
		PartitionPolicyResult.Status expiryError = errorStatus(expiryIssues);
		if (expiryError != null) {
			return expiryError;
		}
		return plan.expiries().isEmpty() && plan.finalizes().isEmpty() ? PartitionPolicyResult.Status.NO_CHANGE
				: PartitionPolicyResult.Status.CHANGES;
	}

	private static PartitionPolicyResult.Status errorStatus(List<PartitionPlanIssue> issues) {
		boolean validation = false;
		boolean unsupported = false;
		for (PartitionPlanIssue issue : issues) {
			if (!issue.isError()) {
				continue;
			}
			switch (issue.code()) {
			case NOT_RANGE_PARTITIONED, UNSUPPORTED_KEY, UNSUPPORTED_OPERATION, PARTITION_FUNCTION_SHARED,
					NOT_SWITCHABLE ->
				unsupported = true;
			default -> validation = true;
			}
		}
		if (validation) {
			return PartitionPolicyResult.Status.VALIDATION_FAILED;
		}
		if (unsupported) {
			return PartitionPolicyResult.Status.UNSUPPORTED;
		}
		return null;
	}

	private static String describe(Dialect dialect, PartitionEnvironment environment) {
		if (environment.productName() != null) {
			return environment.productName()
					+ (environment.productVersion() == null ? "" : " " + environment.productVersion());
		}
		return dialect == null ? "an unknown database" : dialect.toString();
	}

	/**
	 * @return digest of the policy with its defaults resolved
	 */
	public static String policyFingerprint(PartitionPolicy policy) {
		String expiryText = policy.expiry() == null ? "null" : policy.expiry().fingerprintText();
		return PartitionPlanner.sha256(String.join("\n", policy.id(), String.valueOf(policy.schemaName()),
				policy.tableName(), policy.interval().toString(), policy.timeZone().getId(),
				String.valueOf(policy.ahead()), String.valueOf(policy.retentionText()), policy.nameTemplate(),
				expiryText, String.valueOf(policy.defaultPartition()))
				+ (policy.maxPartitions() == null ? "" : "\nmaxPartitions=" + policy.maxPartitions())
				+ (policy.fileGroup() == null ? "" : "\nfileGroup=" + policy.fileGroup())
				+ (policy.partitionBy() == null ? "" : "\npartitionBy=" + policy.partitionBy())
				+ (policy.start() == null ? "" : "\nstart=" + policy.start())
				+ (policy.subpartitionBy() == null ? ""
						: "\nsubpartitionBy=" + policy.subpartitionBy().fingerprintText()));
	}

	private static String stateFingerprint(PartitionEnvironment environment, Dialect dialect, Table table,
			PartitionPlan plan, List<ExistingPartition> partitions, boolean autoPartitioned, String moveTargetFp) {
		StringBuilder builder = new StringBuilder();
		builder.append(environment.productName()).append('\n').append(environment.productVersion()).append('\n')
				.append(dialect).append('\n')
				.append(environment.identifierLimit() == null ? null : environment.identifierLimit().describe())
				.append('\n').append(qualified(table.getSchemaName(), table.getName())).append('\n')
				.append(plan.key() == null ? plan.keyColumn() + "\nnull" : plan.key().fingerprint()).append('\n');
		if (plan.initialization() != null) {
			PlannedInitialization init = plan.initialization();
			builder.append("initialize=true\n");
			builder.append("initKey=").append(init.key().fingerprint()).append('\n');
			builder.append("initSubpartition=")
					.append(init.subpartitionBy() == null ? "null" : init.subpartitionBy().fingerprintText())
					.append('\n');
			for (PlannedPartition p : init.initialPartitions()) {
				builder.append("initPeriod|").append(p.name()).append('|').append(p.bound().lower()).append('|')
						.append(p.bound().upper()).append('\n');
			}
			for (String aux : init.auxiliaryObjects()) {
				builder.append("initAux|").append(aux).append('\n');
			}
		} else if (autoPartitioned) {
			builder.append("autoPartitioned=true\n");
			if (plan.policy().expiry() != null && plan.policy().expiry().targetTable() != null) {
				builder.append("targetTable=").append(plan.policy().expiry().targetTable()).append('\n');
			}
			if (moveTargetFp != null) {
				builder.append("moveTarget=").append(moveTargetFp).append('\n');
			}
			plan.expired().stream()
					.sorted(Comparator.comparing((PlannedPartition p) -> String.valueOf(p.schemaName()))
							.thenComparing(PlannedPartition::name))
					.forEach(p -> builder.append(qualified(p.schemaName(), p.name())).append('|')
							.append(p.bound().type()).append('|')
							.append(p.bound().expression() != null ? p.bound().expression() : p.bound().toString())
							.append('\n'));
		} else {
			partitions.stream()
					.sorted(Comparator.comparing((ExistingPartition p) -> String.valueOf(p.schemaName()))
							.thenComparing(ExistingPartition::name))
					.forEach(p -> builder.append(qualified(p.schemaName(), p.name())).append('|')
							.append(p.bound().type()).append('|')
							.append(p.bound().expression() != null ? p.bound().expression() : p.bound().toString())
							.append(p.kind() == ExistingPartition.Kind.TABLE ? "" : "|" + p.kind())
							.append(p.detachPending() ? "|detachPending" : "").append('\n'));
		}
		return PartitionPlanner.sha256(builder.toString());
	}

	private static String periods(PartitionPlan plan) {
		StringBuilder builder = new StringBuilder();
		if (plan.initialization() != null) {
			PlannedInitialization init = plan.initialization();
			builder.append("initialize|").append(init.key().describe()).append('|')
					.append(init.subpartitionBy() == null ? "null" : init.subpartitionBy().fingerprintText())
					.append('\n');
			for (PlannedPartition p : init.initialPartitions()) {
				builder.append("init|").append(p.name()).append('|').append(p.bound().lower()).append('|')
						.append(p.bound().upper()).append('\n');
			}
		}
		for (PlannedPartition create : plan.creates()) {
			builder.append(create.name()).append('|').append(create.bound().lower()).append('|')
					.append(create.bound().upper());
			if (create.defaultRowMove() != null) {
				builder.append("|moveDefaultRows|").append(create.defaultRowMove().rows());
			}
			builder.append('\n');
		}
		for (PlannedPartition finalize : plan.finalizes()) {
			builder.append("finalize|").append(finalize.schemaName()).append('.').append(finalize.name()).append('\n');
		}
		for (PlannedPartition expiry : plan.expiries()) {
			String tag = switch (expiry.effectiveExpiryAction()) {
			case DROP_PARTITION -> "dropPartition|";
			case MOVE -> "movePartition|";
			default -> "detach|";
			};
			builder.append(tag).append(expiry.schemaName()).append('.').append(expiry.name()).append('\n');
		}
		builder.append(plan.expiryDeferred()).append('\n');
		builder.append(plan.retentionBoundary());
		return builder.toString();
	}

	static String qualified(String schemaName, String name) {
		return schemaName == null ? name : schemaName + "." + name;
	}

	private static PartitionPlanIssue error(Code code, String message) {
		return new PartitionPlanIssue(Severity.ERROR, code, null, null, message);
	}
}
