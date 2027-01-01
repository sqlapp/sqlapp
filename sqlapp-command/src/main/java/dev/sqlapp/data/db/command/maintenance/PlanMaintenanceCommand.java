package dev.sqlapp.data.db.command.maintenance;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.time.Instant;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.sqlapp.data.db.command.AbstractDataSourceCommand;
import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.DatabaseIdentity;
import dev.sqlapp.data.db.maintenance.MaintenanceKind;
import dev.sqlapp.data.db.maintenance.TableIdentity;
import dev.sqlapp.data.db.maintenance.partition.DefaultPartitionRows;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplySupport;
import dev.sqlapp.data.db.maintenance.partition.PartitionEnvironment;
import dev.sqlapp.data.db.maintenance.partition.PartitionInspector;
import dev.sqlapp.data.db.maintenance.partition.PartitionKey;
import dev.sqlapp.data.db.maintenance.partition.PartitionMaintenance;
import dev.sqlapp.data.db.maintenance.partition.PartitionMaintenanceResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanOptions;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanReport;
import dev.sqlapp.data.db.maintenance.partition.PartitionPlanTargets;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicyResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionRetirement;
import dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport;
import dev.sqlapp.data.db.maintenance.purge.CountMode;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPlanResult;
import dev.sqlapp.data.db.maintenance.index.IndexMaintenance;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;
import dev.sqlapp.data.db.maintenance.index.IndexPolicyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeMaintenance;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicyResult;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsMaintenance;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicy;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicyResult;
import dev.sqlapp.data.schemas.Catalog;
import lombok.Getter;
import lombok.Setter;

/**
 * Plans database maintenance from a maintenance policy file. It reads the
 * database and applies nothing.
 * <p>
 * The plan is written as JSON to {@link #getOutputFile()} when it is set, with
 * one section for each kind planned (see {@link MaintenancePlanFile}), and as
 * text to the console. When a policy is UNSUPPORTED or VALIDATION_FAILED the
 * command fails after writing the plan, unless {@link #isFailOnProblems()} is
 * {@code false}. Row purge counts the rows to delete as set by
 * {@link #getCountMode()}: by default up to {@code maxRowsPerRun + 1} rows.
 * </p>
 */
@Getter
@Setter
public class PlanMaintenanceCommand extends AbstractDataSourceCommand {

	/** YAML maintenance policy file. */
	private File policyFile;
	/** JSON plan to write, or {@code null}. */
	private File outputFile;
	/** Kinds to plan; empty for every section of the policy file. */
	private Set<MaintenanceKind> only = Set.of();
	/** Time to plan for, or {@code null} for the current time. */
	private Instant baseTime;
	/**
	 * Directory of the apply records, read to plan the archive and drop of detached
	 * tables, or {@code null} for {@code <baseDirectory>/maintenance/runs}.
	 */
	private File runDirectory;
	/**
	 * Directory the default run directory is under, or {@code null} for the
	 * directory of the policy file.
	 */
	private File baseDirectory;

	/**
	 * Fails when a policy is UNSUPPORTED or VALIDATION_FAILED, or an archive or
	 * drop has an error.
	 */
	private boolean failOnProblems = true;

	/**
	 * How row purge counts the rows to delete: {@code BOUNDED} (default) counts up
	 * to {@code maxRowsPerRun + 1}, {@code EXACT} counts all of them and
	 * {@code NONE} does not count.
	 */
	private CountMode countMode = CountMode.BOUNDED;

	/** Result of the indexes section, or {@code null} when it was not planned. */
	private List<IndexPolicyResult> indexResults;

	/** Result of the statistics section, or {@code null} when it was not planned. */
	private List<StatisticsPolicyResult> statisticsResults;

	/** Result of the rowPurge section, or {@code null} when it was not planned. */
	private List<RowPurgePolicyResult> rowPurgeResults;

	/** Result of the partitions section, or {@code null} when it was not planned. */
	private PartitionMaintenanceResult partitionResult;

	/** Result of the housekeeping section, or {@code null} when it was not planned. */
	private HousekeepingPlanResult housekeepingResult;

	private PartitionPlanTargets partitionTargets = PartitionPlanTargets.UNKNOWN;

	@Override
	protected void doRun() {
		if (policyFile == null) {
			throw new CommandException("policyFile is required");
		}
		final MaintenancePolicyFile.Policies policies = MaintenancePolicyFile.read(policyFile);
		final Set<MaintenanceKind> kinds = MaintenanceKinds.select(policies, only);
		final Map<MaintenanceKind, Map<String, Object>> sections = new EnumMap<>(MaintenanceKind.class);
		final StringBuilder text = new StringBuilder();
		if (!policies.enabled()) {
			info("Maintenance is disabled in the policy file (enabled: false); nothing is planned.");
			if (outputFile != null) {
				write(outputFile, MaintenancePlanFile.toJson(sections));
			}
			return;
		}
		if (kinds.contains(MaintenanceKind.PARTITIONS)) {
			final List<String> disabled = policies.disabledPolicies(MaintenanceKind.PARTITIONS);
			if (policies.partitions().isEmpty()) {
				text.append("[").append(MaintenanceKind.PARTITIONS.sectionName()).append("] DISABLED: ")
						.append(String.join(", ", disabled)).append(System.lineSeparator());
			} else {
				planPartitions(policies.partitions());
				sections.put(MaintenanceKind.PARTITIONS, PartitionPlanReport.toMap(partitionResult, partitionTargets));
				text.append("[").append(MaintenanceKind.PARTITIONS.sectionName()).append("]")
						.append(System.lineSeparator());
				appendDisabledPolicies(text, disabled);
				text.append(PartitionPlanReport.toText(partitionResult, partitionTargets));
			}
		}
		if (kinds.contains(MaintenanceKind.ROW_PURGE)) {
			final List<String> disabled = policies.disabledPolicies(MaintenanceKind.ROW_PURGE);
			if (policies.rowPurge().isEmpty()) {
				text.append("[").append(MaintenanceKind.ROW_PURGE.sectionName()).append("] DISABLED: ")
						.append(String.join(", ", disabled)).append(System.lineSeparator());
			} else {
				sections.put(MaintenanceKind.ROW_PURGE, planRowPurge(policies.rowPurge()));
				text.append("[").append(MaintenanceKind.ROW_PURGE.sectionName()).append("]")
						.append(System.lineSeparator());
				appendDisabledPolicies(text, disabled);
				text.append(RowPurgePlanReport.toText(rowPurgeResults));
			}
		}
		if (kinds.contains(MaintenanceKind.INDEXES)) {
			final List<String> disabled = policies.disabledPolicies(MaintenanceKind.INDEXES);
			if (policies.indexes().isEmpty()) {
				text.append("[").append(MaintenanceKind.INDEXES.sectionName()).append("] DISABLED: ")
						.append(String.join(", ", disabled)).append(System.lineSeparator());
			} else {
				sections.put(MaintenanceKind.INDEXES, planIndexes(policies.indexes()));
				text.append("[").append(MaintenanceKind.INDEXES.sectionName()).append("]")
						.append(System.lineSeparator());
				appendDisabledPolicies(text, disabled);
				text.append(IndexPlanReport.toText(indexResults));
			}
		}
		if (kinds.contains(MaintenanceKind.STATISTICS)) {
			final List<String> disabled = policies.disabledPolicies(MaintenanceKind.STATISTICS);
			if (policies.statistics().isEmpty()) {
				text.append("[").append(MaintenanceKind.STATISTICS.sectionName()).append("] DISABLED: ")
						.append(String.join(", ", disabled)).append(System.lineSeparator());
			} else {
				sections.put(MaintenanceKind.STATISTICS, planStatistics(policies.statistics()));
				text.append("[").append(MaintenanceKind.STATISTICS.sectionName()).append("]")
						.append(System.lineSeparator());
				appendDisabledPolicies(text, disabled);
				text.append(StatisticsPlanReport.toText(statisticsResults));
			}
		}
		if (kinds.contains(MaintenanceKind.HOUSEKEEPING)) {
			if (policies.housekeeping() == null) {
				text.append("[").append(MaintenanceKind.HOUSEKEEPING.sectionName()).append("] DISABLED")
						.append(System.lineSeparator());
			} else {
				try {
					this.housekeepingResult = RunRecordHousekeeper.plan(runDirectory().toPath(),
							policies.housekeeping(), baseTime != null ? baseTime : Instant.now());
				} catch (final IOException e) {
					throw new CommandException("Housekeeping could not be planned: " + e.getMessage(), e);
				}
				sections.put(MaintenanceKind.HOUSEKEEPING, HousekeepingPlanReport.toMap(housekeepingResult));
				text.append("[").append(MaintenanceKind.HOUSEKEEPING.sectionName()).append("]")
						.append(System.lineSeparator()).append(HousekeepingPlanReport.toText(housekeepingResult));
			}
		}
		if (outputFile != null) {
			write(outputFile, MaintenancePlanFile.toJson(sections));
		}
		info(text.toString());
		final List<String> problems = new java.util.ArrayList<>();
		if (partitionResult != null) {
			final String problem = partitionProblems();
			if (problem != null) {
				problems.add(problem);
			}
		}
		if (failOnProblems && rowPurgeResults != null) {
			final List<String> ids = rowPurgeResults.stream().filter(r -> r.status().isProblem())
					.map(r -> r.policy().id() + "=" + r.status()).toList();
			if (!ids.isEmpty()) {
				problems.add("Row purge plan has problems: " + ids);
			}
		}
		if (failOnProblems && indexResults != null) {
			final List<String> ids = indexResults.stream()
					.filter(r -> r.status() == IndexPolicyResult.Status.UNSUPPORTED
							|| r.status() == IndexPolicyResult.Status.VALIDATION_FAILED)
					.map(r -> r.policy().id() + "=" + r.status()).toList();
			if (!ids.isEmpty()) {
				problems.add("Index maintenance plan has problems: " + ids);
			}
		}
		if (failOnProblems && statisticsResults != null) {
			final List<String> ids = statisticsResults.stream().filter(r -> r.status().isProblem())
					.map(r -> r.policy().id() + "=" + r.status()).toList();
			if (!ids.isEmpty()) {
				problems.add("Statistics maintenance plan has problems: " + ids);
			}
		}
		if (!problems.isEmpty()) {
			throw new CommandException(String.join("; ", problems));
		}
	}

	private Map<String, Object> planIndexes(final List<IndexPolicy> policies) {
		final Map<String, Object> section = new LinkedHashMap<>();
		executeNoTran(getDataSource(), connection -> {
			final Dialect dialect = this.getDialect(connection);
			final IndexMaintenance.Plan plan = IndexMaintenance.plan(connection, dialect, policies);
			this.indexResults = plan.results();
			final MaintenanceSessionSupport session = dialect.createMaintenanceSessionSupport();
			final DatabaseIdentity identity = session == null ? DatabaseIdentity.UNKNOWN : session.identify(connection);
			section.putAll(IndexPlanReport.toMap(indexResults, identity, plan.environment()));
		});
		return section;
	}

	private Map<String, Object> planStatistics(final List<StatisticsPolicy> policies) {
		final Map<String, Object> section = new LinkedHashMap<>();
		executeNoTran(getDataSource(), connection -> {
			final Dialect dialect = this.getDialect(connection);
			this.statisticsResults = StatisticsMaintenance.plan(connection, dialect, policies);
			final MaintenanceSessionSupport session = dialect.createMaintenanceSessionSupport();
			final DatabaseIdentity identity = session == null ? DatabaseIdentity.UNKNOWN : session.identify(connection);
			section.putAll(StatisticsPlanReport.toMap(statisticsResults, identity));
		});
		return section;
	}

	private Map<String, Object> planRowPurge(final List<RowPurgePolicy> policies) {
		final Instant time = baseTime != null ? baseTime : Instant.now();
		final Map<String, Object> section = new LinkedHashMap<>();
		executeNoTran(getDataSource(), connection -> {
			final Dialect dialect = this.getDialect(connection);
			this.rowPurgeResults = RowPurgeMaintenance.plan(connection, dialect,
					readRowPurgeTables(connection, dialect, policies), policies, time, countMode);
			final MaintenanceSessionSupport session = dialect.createMaintenanceSessionSupport();
			final DatabaseIdentity identity = session == null ? DatabaseIdentity.UNKNOWN : session.identify(connection);
			section.putAll(RowPurgePlanReport.toMap(rowPurgeResults, identity, time, countMode));
		});
		return section;
	}

	/**
	 * Reads the tables of the row purge policies; see {@link RowPurgeCatalogReader}.
	 */
	protected List<dev.sqlapp.data.schemas.Table> readRowPurgeTables(final Connection connection,
			final Dialect dialect, final List<RowPurgePolicy> policies) {
		return RowPurgeCatalogReader.read(connection, dialect, policies);
	}

	private void planPartitions(final List<PartitionPolicy> policies) {
		executeNoTran(getDataSource(), connection -> {
			final Dialect dialect = this.getDialect(connection);
			final PartitionInspector inspector = dialect.createPartitionInspector();
			final PartitionEnvironment environment = inspector != null ? inspector.observe(connection)
					: observe(connection);
			final Catalog catalog = readCatalog(connection, dialect, policies);
			final PartitionApplySupport support = dialect.createPartitionApplySupport();
			this.partitionResult = PartitionMaintenance.plan(catalog, policies,
					new PartitionPlanOptions(dialect, environment, baseTime,
							DefaultPartitionRows.reader(connection, support, dialect.createPartitionDdlFactory()),
							PartitionKey.resolver(connection, support),
							PartitionPlanOptions.TableEmptyChecker.of(connection, support),
							PartitionPlanOptions.TableBlockerChecker.of(connection, support)));
			this.partitionTargets = targets(connection, dialect, partitionResult);
		});
	}

	private String partitionProblems() {
		if (failOnProblems && partitionTargets.hasRetirementErrors() && partitionResult.isSuccessful()) {
			return "Partition maintenance plan has problems: the archive or drop of detached tables has errors";
		}
		if (failOnProblems && !partitionResult.isSuccessful()) {
			final Map<PartitionPolicyResult.Status, Integer> summary = partitionResult.summary();
			return "Partition maintenance plan has problems: unsupported "
					+ summary.get(PartitionPolicyResult.Status.UNSUPPORTED) + ", validation failed "
					+ summary.get(PartitionPolicyResult.Status.VALIDATION_FAILED);
		}
		return null;
	}

	/**
	 * Reads the database identity and the OID of each resolved table, so that the
	 * plan can be approved. A part that cannot be read is left out.
	 */
	private PartitionPlanTargets targets(final Connection connection, final Dialect dialect,
			final PartitionMaintenanceResult result) throws SQLException {
		final PartitionApplySupport support = dialect.createPartitionApplySupport();
		if (support == null) {
			return PartitionPlanTargets.UNKNOWN;
		}
		final Map<String, TableIdentity> parents = new LinkedHashMap<>();
		for (final PartitionPolicyResult policyResult : result.results()) {
			if (policyResult.tableName() == null) {
				continue;
			}
			final TableIdentity parent = support.resolveTable(connection, policyResult.schemaName(),
					policyResult.tableName());
			if (parent != null) {
				parents.put(policyResult.policy().id(), parent);
			}
		}
		final DatabaseIdentity identity = support.identify(connection);
		final Map<String, PartitionRetirement.Plan> retirements = new LinkedHashMap<>();
		final FileRunRecorder records = new FileRunRecorder(runDirectory().toPath());
		final Instant now = result.baseTime();
		for (final PartitionPolicyResult policyResult : result.results()) {
			final PartitionPolicy policy = policyResult.policy();
			final TableIdentity parent = parents.get(policy.id());
			if (policy.expiry() == null || !policy.expiry().retires() || parent == null) {
				continue;
			}
			retirements.put(policy.id(), PartitionRetirement.plan(connection, support,
					dialect.createPartitionDdlFactory(), policy, parent, identity, records, now, null));
		}
		return new PartitionPlanTargets(identity, parents, retirements);
	}

	/**
	 * @return directory of the apply records: the one set, or
	 *         {@code <baseDirectory>/maintenance/runs}
	 */
	public File runDirectory() {
		return MaintenanceRunDirectory.resolve(runDirectory, baseDirectory, policyFile);
	}

	private static PartitionEnvironment observe(Connection connection) throws SQLException {
		final DatabaseMetaData metaData = connection.getMetaData();
		return new PartitionEnvironment(metaData.getDatabaseProductName(), metaData.getDatabaseProductVersion(), null);
	}

	/**
	 * Reads the tables to plan with; see {@link PartitionCatalogReader}.
	 */
	protected Catalog readCatalog(final Connection connection, final Dialect dialect,
			final List<PartitionPolicy> policies) {
		return PartitionCatalogReader.read(connection, dialect, policies);
	}

	private static void appendDisabledPolicies(final StringBuilder text, final List<String> disabled) {
		if (!disabled.isEmpty()) {
			text.append("Disabled policies skipped: ").append(String.join(", ", disabled))
					.append(System.lineSeparator());
		}
	}

	private static void write(final File file, final String text) {
		try {
			final File parent = file.getAbsoluteFile().getParentFile();
			if (parent != null) {
				Files.createDirectories(parent.toPath());
			}
			Files.writeString(file.toPath(), text, StandardCharsets.UTF_8);
		} catch (final IOException e) {
			throw new CommandException("Maintenance plan cannot be written: " + file, e);
		}
	}
}
