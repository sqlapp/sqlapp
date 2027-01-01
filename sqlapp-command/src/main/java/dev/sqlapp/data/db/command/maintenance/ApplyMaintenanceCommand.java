package dev.sqlapp.data.db.command.maintenance;

import java.io.File;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.sql.DataSource;

import dev.sqlapp.data.db.command.AbstractDataSourceCommand;
import dev.sqlapp.data.db.command.exceptions.CommandException;
import dev.sqlapp.data.db.dialect.Dialect;
import dev.sqlapp.data.db.maintenance.MaintenanceKind;
import dev.sqlapp.data.db.maintenance.MaintenanceOperation;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplier;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplyOptions;
import dev.sqlapp.data.db.maintenance.partition.PartitionApplyResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionApprovedPlan;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiry;
import dev.sqlapp.data.db.maintenance.partition.PartitionExpiryResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionParentApplyResult;
import dev.sqlapp.data.db.maintenance.partition.PartitionPolicy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeApplier;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeApplyOptions;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeApplyResult;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeApprovedPlan;
import dev.sqlapp.data.db.maintenance.purge.RowPurgePolicy;
import dev.sqlapp.data.db.maintenance.purge.RowPurgeTableResult;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsApplier;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsApplyOptions;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsApplyResult;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsApprovedPlan;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsItemResult;
import dev.sqlapp.data.db.maintenance.statistics.StatisticsPolicy;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingApplyResult;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPlanResult;
import dev.sqlapp.data.db.maintenance.housekeeping.HousekeepingPolicy;
import dev.sqlapp.data.db.maintenance.index.IndexApplier;
import dev.sqlapp.data.db.maintenance.index.IndexApplyOptions;
import dev.sqlapp.data.db.maintenance.index.IndexApplyResult;
import dev.sqlapp.data.db.maintenance.index.IndexApprovedPlan;
import dev.sqlapp.data.db.maintenance.index.IndexItemResult;
import dev.sqlapp.data.db.maintenance.index.IndexPolicy;
import lombok.Getter;
import lombok.Setter;

import tools.jackson.databind.JsonNode;

/**
 * Applies database maintenance from a maintenance policy file, kind by kind in
 * the order of {@link MaintenanceKind}.
 * <p>
 * Partitions: the missing partitions of the current and the coming periods are
 * created. Expired partitions are detached, dropped or moved only when the
 * policy has an {@code expiry} operation and {@link #getAllowedOperations()}
 * allows it; otherwise they are reported. A policy operation that is not
 * allowed fails the run. Rows of a new partition are moved out of the default
 * partition only when the policy asks for it and
 * {@link MaintenanceOperation#PARTITION_DEFAULT_ROW_MOVE} is allowed; otherwise
 * the table is {@code NOT_ALLOWED}.
 * </p>
 * <p>
 * Row purge: expired rows are deleted in batches only when the policy has
 * {@code action: DELETE} and {@link MaintenanceOperation#ROW_DELETE} is
 * allowed; otherwise the policy is {@code NOT_ALLOWED}, which is reported and
 * does not fail the run. With an approved plan, the plan and its cutoff must
 * match the live state.
 * </p>
 * <p>
 * All kinds of one apply share one run directory under
 * {@link #getRunDirectory()}, by default
 * {@code <baseDirectory>/maintenance/runs}, and one run ID. When the record
 * cannot be written, nothing is applied. A kind that fails does not stop the
 * later kinds; the command fails at the end. Partitions fail the run unless
 * every table, and the expiry of every table, is APPLIED, NO_CHANGE or
 * VERIFIED_APPLIED and every record is written. Expired partitions left for
 * later runs by {@code maxPerRun} do not fail the run; their count is shown.
 * Row purge fails the run on {@code NOT_APPLIED}, {@code PARTIAL_FAILED},
 * {@code FAILED} or {@code COMMIT_UNCERTAIN}, or a record not written. With an
 * Indexes fail the run on {@code VALIDATION_FAILED}, {@code NOT_APPLIED} or
 * {@code FAILED}; an offline rebuild runs only with
 * {@link MaintenanceOperation#INDEX_REBUILD_OFFLINE}. No index operation starts
 * after {@link #getMaxDuration()} from the start of the apply; resumable
 * rebuilds pause at it. Statistics fail the run on the same statuses and start
 * no update after {@code maxDuration} either. With an
 * approved plan that has no section for a kind, that kind is not applied and is
 * reported as {@code NOT_APPROVED}; this does not fail the run.
 * </p>
 */
@Getter
@Setter
public class ApplyMaintenanceCommand extends AbstractDataSourceCommand {

	/** YAML maintenance policy file. */
	private File policyFile;
	/** Approved plan, written by {@link PlanMaintenanceCommand}, or {@code null}. */
	private File approvedPlanFile;
	/** Optional fixed JSON summary output file for monitoring or notifications. */
	private File outputFile;
	/** Kinds to apply; empty for every section of the policy file. */
	private Set<MaintenanceKind> only = Set.of();
	/** Directory of the records, or {@code null} for the default. */
	private File runDirectory;
	/**
	 * Directory the default run directory is under, or {@code null} for the
	 * directory of the policy file.
	 */
	private File baseDirectory;
	/** Longest wait for one lock. */
	private Duration lockTimeout = PartitionApplyOptions.DEFAULT_LOCK_TIMEOUT;
	/**
	 * Longest time of one statement, for the kinds made of short statements
	 * (partitions).
	 */
	private Duration statementTimeout = PartitionApplyOptions.DEFAULT_STATEMENT_TIMEOUT;
	/** Operations the apply may run that remove data or block a table; none by default. */
	private Set<MaintenanceOperation> allowedOperations = Set.of();
	/**
	 * Largest difference of the clocks of the database and the apply for expiry
	 * operations to run.
	 */
	private Duration maxClockSkew = PartitionApplyOptions.DEFAULT_MAX_CLOCK_SKEW;

	/**
	 * Longest time of the whole apply for the kinds made of long statements
	 * (indexes and statistics): no operation starts after it, and a resumable rebuild pauses at
	 * it. {@code null} (default) for no limit.
	 */
	private Duration maxDuration;

	private Clock clock = Clock.systemUTC();

	/** Result of the partitions section, or {@code null} when it was not applied. */
	private PartitionApplyResult partitionResult;

	/** Result of the rowPurge section, or {@code null} when it was not applied. */
	private RowPurgeApplyResult rowPurgeResult;

	/** Result of the indexes section, or {@code null} when it was not applied. */
	private IndexApplyResult indexResult;

	/** Result of the statistics section, or {@code null} when it was not applied. */
	private StatisticsApplyResult statisticsResult;

	/** Result of the housekeeping section, or {@code null} when it was not applied. */
	private HousekeepingApplyResult housekeepingResult;

	/** Kinds not applied because the approved plan has no section for them. */
	private Set<MaintenanceKind> notApproved = Set.of();

	private Path runRecordDirectory;

	private Path runLogFile;

	@Getter(lombok.AccessLevel.NONE)
	@Setter(lombok.AccessLevel.NONE)
	private StringBuilder runLog;

	@Override
	protected void doRun() {
		if (policyFile == null) {
			throw new CommandException("policyFile is required");
		}
		this.runRecordDirectory = null;
		this.runLogFile = null;
		this.partitionResult = null;
		this.rowPurgeResult = null;
		this.indexResult = null;
		this.statisticsResult = null;
		this.housekeepingResult = null;
		this.runLog = new StringBuilder();
		final MaintenancePolicyFile.Policies policies = MaintenancePolicyFile.read(policyFile);
		final Set<MaintenanceKind> kinds = MaintenanceKinds.select(policies, only);
		final File records = runDirectory();
		final MaintenanceRunFiles files = new MaintenanceRunFiles(records.toPath());
		if (!policies.enabled()) {
			final List<String> failures = new java.util.ArrayList<>();
			try {
				this.notApproved = Set.of();
				info("Maintenance is disabled in the policy file (enabled: false); nothing is applied.");
			} finally {
				closeDataSource();
				if (outputFile != null) {
					try {
						MaintenanceRunFiles.writeJsonAtomically(outputFile.toPath(),
								buildSummaryOutput(files, failures, policies));
					} catch (final java.io.IOException e) {
						failures.add("The summary output could not be written: " + e.getMessage());
					}
				}
				this.runLog = null;
			}
			if (!failures.isEmpty()) {
				throw new CommandException(failures.getFirst());
			}
			return;
		}
		final Set<MaintenanceKind> activeKinds = EnumSet.noneOf(MaintenanceKind.class);
		for (final MaintenanceKind kind : kinds) {
			if (hasEnabledPolicies(policies, kind)) {
				activeKinds.add(kind);
				final List<String> disabled = policies.disabledPolicies(kind);
				if (!disabled.isEmpty()) {
					info("[" + kind.sectionName() + "] Disabled policies skipped: " + String.join(", ", disabled));
				}
			} else {
				final List<String> disabled = policies.disabledPolicies(kind);
				info("[" + kind.sectionName() + "] DISABLED: "
						+ (disabled.isEmpty() ? "section is disabled" : String.join(", ", disabled))
						+ "; nothing is applied");
			}
		}
		if (activeKinds.isEmpty()) {
			final List<String> failures = new java.util.ArrayList<>();
			try {
				this.notApproved = Set.of();
			} finally {
				closeDataSource();
				if (outputFile != null) {
					try {
						MaintenanceRunFiles.writeJsonAtomically(outputFile.toPath(),
								buildSummaryOutput(files, failures, policies));
					} catch (final java.io.IOException e) {
						failures.add("The summary output could not be written: " + e.getMessage());
					}
				}
				this.runLog = null;
			}
			if (!failures.isEmpty()) {
				throw new CommandException(failures.getFirst());
			}
			return;
		}
		final JsonNode approved = approvedPlanFile == null ? null : MaintenancePlanFile.read(approvedPlanFile);
		final Set<MaintenanceKind> skipped = EnumSet.noneOf(MaintenanceKind.class);
		if (approved != null) {
			for (final MaintenanceKind kind : activeKinds) {
				if (MaintenancePlanFile.section(approved, kind) == null) {
					skipped.add(kind);
					info("[" + kind.sectionName() + "] NOT_APPROVED: the approved plan has no "
							+ kind.sectionName() + " section; nothing of this kind is applied");
				}
			}
		}
		this.notApproved = Set.copyOf(skipped);
		final PartitionApprovedPlan approvedPartitions = activeKinds.contains(MaintenanceKind.PARTITIONS)
				&& !skipped.contains(MaintenanceKind.PARTITIONS) && approved != null
						? ApprovedPlanFile.read(MaintenancePlanFile.section(approved, MaintenanceKind.PARTITIONS))
						: null;
		final RowPurgeApprovedPlan approvedRowPurge = activeKinds.contains(MaintenanceKind.ROW_PURGE)
				&& !skipped.contains(MaintenanceKind.ROW_PURGE) && approved != null
						? RowPurgePlanReport.readApproved(MaintenancePlanFile.section(approved, MaintenanceKind.ROW_PURGE))
						: null;
		final IndexApprovedPlan approvedIndexes = activeKinds.contains(MaintenanceKind.INDEXES)
				&& !skipped.contains(MaintenanceKind.INDEXES) && approved != null
						? IndexPlanReport.readApproved(MaintenancePlanFile.section(approved, MaintenanceKind.INDEXES))
						: null;
		final StatisticsApprovedPlan approvedStatistics = activeKinds.contains(MaintenanceKind.STATISTICS)
				&& !skipped.contains(MaintenanceKind.STATISTICS) && approved != null
						? StatisticsPlanReport
								.readApproved(MaintenancePlanFile.section(approved, MaintenanceKind.STATISTICS))
						: null;
		if (maxDuration != null && (maxDuration.isNegative() || maxDuration.isZero())) {
			throw new CommandException("maxDuration must be positive: " + maxDuration);
		}
		final java.time.Instant deadline = maxDuration == null ? null : clock.instant().plus(maxDuration);
		final List<String> failures = new java.util.ArrayList<>();
		try (MaintenanceRunLock runLock = MaintenanceRunLock.tryAcquire(records.toPath())) {
			try {
				if (activeKinds.contains(MaintenanceKind.PARTITIONS) && !skipped.contains(MaintenanceKind.PARTITIONS)) {
					addFailure(failures, () -> applyPartitions(policies.partitions(), files, approvedPartitions));
				}
				if (activeKinds.contains(MaintenanceKind.ROW_PURGE) && !skipped.contains(MaintenanceKind.ROW_PURGE)) {
					addFailure(failures, () -> applyRowPurge(policies.rowPurge(), files, approvedRowPurge));
				}
				if (activeKinds.contains(MaintenanceKind.INDEXES) && !skipped.contains(MaintenanceKind.INDEXES)) {
					addFailure(failures, () -> applyIndexes(policies.indexes(), files, approvedIndexes, deadline));
				}
				if (activeKinds.contains(MaintenanceKind.STATISTICS) && !skipped.contains(MaintenanceKind.STATISTICS)) {
					addFailure(failures,
							() -> applyStatistics(policies.statistics(), files, approvedStatistics, deadline));
				}
				if (activeKinds.contains(MaintenanceKind.HOUSEKEEPING)
						&& !skipped.contains(MaintenanceKind.HOUSEKEEPING)) {
					addFailure(failures, () -> applyHousekeeping(policies.housekeeping(), files));
				}
			} finally {
				closeDataSource();
				this.runRecordDirectory = files.getRunDirectory();
				if (files.isStarted()) {
					try {
						files.finish(failures.isEmpty());
					} catch (final java.io.IOException e) {
						failures.add("The end of the run could not be recorded: " + e.getMessage());
					}
					if (runLog != null) {
						for (final String failure : failures) {
							appendRunLog("ERROR", failure);
						}
						try {
							files.writeText("run.log", runLog.toString());
							this.runLogFile = files.getRunDirectory().resolve("run.log");
						} catch (final java.io.IOException e) {
							warn("The run log could not be written: " + e.getMessage());
						}
					}
				}
				if (outputFile != null) {
					try {
						MaintenanceRunFiles.writeJsonAtomically(outputFile.toPath(),
								buildSummaryOutput(files, failures, policies));
					} catch (final java.io.IOException e) {
						failures.add("The summary output could not be written: " + e.getMessage());
					}
				}
				this.runLog = null;
			}
		}
		if (failures.size() == 1) {
			throw new CommandException(failures.getFirst());
		}
		if (!failures.isEmpty()) {
			throw new CommandException("Maintenance was not fully applied: " + String.join("; ", failures));
		}
	}

	/** Runs one kind; a failure of the kind is kept, so the later kinds still run. */
	private static void addFailure(final List<String> failures, final java.util.function.Supplier<String> kind) {
		try {
			final String failure = kind.get();
			if (failure != null) {
				failures.add(failure);
			}
		} catch (final CommandException e) {
			failures.add(e.getMessage());
		}
	}

	/**
	 * @return why the row purge failed, or {@code null}
	 */
	private String applyRowPurge(final List<RowPurgePolicy> policies, final MaintenanceRunFiles files,
			final RowPurgeApprovedPlan approved) {
		final RowPurgeApplyOptions options = new RowPurgeApplyOptions(
				partitionResult != null ? partitionResult.run().runId() : null, lockTimeout, statementTimeout,
				maxClockSkew, allowedOperations.contains(MaintenanceOperation.ROW_DELETE), approved);
		final FileRowPurgeRecorder recorder = new FileRowPurgeRecorder(files);
		final DataSource dataSource = getDataSource();
		Connection connection = null;
		try {
			connection = dataSource.getConnection();
			final Dialect dialect = this.getDialect(connection);
			this.rowPurgeResult = new RowPurgeApplier(clock).apply(connection, dialect, policies, options,
					(c, p) -> RowPurgeCatalogReader.read(c, dialect, p), recorder);
		} catch (final SQLException e) {
			throw new CommandException("Row purge could not be applied: " + e.getMessage(), e);
		} catch (final dev.sqlapp.data.db.maintenance.purge.RowPurgeApplyException e) {
			throw new CommandException("Row purge could not be applied: " + e.getMessage(), e);
		} finally {
			release(dataSource, connection, rowPurgeResult == null ? null : switch (rowPurgeResult.connectionState()) {
			case OPEN -> PartitionApplyResult.ConnectionState.OPEN;
			case DISCARDED_AND_CLOSED -> PartitionApplyResult.ConnectionState.DISCARDED_AND_CLOSED;
			case DISCARDED -> PartitionApplyResult.ConnectionState.DISCARDED;
			});
		}
		final RowPurgeApplyResult result = rowPurgeResult;
		info("[" + MaintenanceKind.ROW_PURGE.sectionName() + "]" + System.lineSeparator() + summary(result));
		if (!result.isSuccessful()) {
			return "Row purge was not fully applied: " + result.results().stream()
					.filter(r -> r.status().isFailure() || r.recordFailed()).map(r -> r.policyId() + "=" + r.status())
					.toList() + (result.recordFailed() ? ", the end of the row purge could not be recorded" : "")
					+ "; see " + files.getRunDirectory();
		}
		return null;
	}

	/** @return the run ID of a kind applied before, or {@code null} */
	private String earlierRunId() {
		if (partitionResult != null) {
			return partitionResult.run().runId();
		}
		if (rowPurgeResult != null) {
			return rowPurgeResult.run().runId();
		}
		return indexResult != null ? indexResult.run().runId() : null;
	}

	/**
	 * @return why the index maintenance failed, or {@code null}
	 */
	private String applyIndexes(final List<IndexPolicy> policies, final MaintenanceRunFiles files,
			final IndexApprovedPlan approved, final java.time.Instant deadline) {
		final FileIndexRecorder recorder = new FileIndexRecorder(files);
		final DataSource dataSource = getDataSource();
		Connection connection = null;
		try {
			connection = dataSource.getConnection();
			final Dialect dialect = this.getDialect(connection);
			final dev.sqlapp.data.db.maintenance.MaintenanceSessionSupport session = dialect
					.createMaintenanceSessionSupport();
			java.util.Set<String> own = java.util.Set.of();
			if (session != null) {
				final List<String> problems = new java.util.ArrayList<>();
				own = FileIndexRecorder.ownPausedRebuilds(files.getRunsDirectory(), session.identify(connection),
						problems);
				problems.forEach(p -> warn("An earlier index record cannot be read: " + p));
			}
			final IndexApplyOptions options = new IndexApplyOptions(earlierRunId(), lockTimeout, deadline,
					allowedOperations.contains(MaintenanceOperation.INDEX_REBUILD_OFFLINE), approved, own);
			this.indexResult = new IndexApplier(clock).apply(connection, dialect, policies, options, recorder);
		} catch (final SQLException | java.io.IOException e) {
			throw new CommandException("Index maintenance could not be applied: " + e.getMessage(), e);
		} finally {
			release(dataSource, connection, null);
		}
		final IndexApplyResult result = indexResult;
		info("[" + MaintenanceKind.INDEXES.sectionName() + "]" + System.lineSeparator() + summary(result));
		if (!result.isSuccessful()) {
			return "Index maintenance was not fully applied: " + result.results().stream()
					.filter(r -> r.status().isFailure()).map(r -> r.policyId() + "=" + r.status()).toList()
					+ (result.recordFailed() ? ", a record could not be written" : "") + "; see "
					+ files.getRunDirectory();
		}
		return null;
	}

	/**
	 * @return why the statistics maintenance failed, or {@code null}
	 */
	private String applyStatistics(final List<StatisticsPolicy> policies, final MaintenanceRunFiles files,
			final StatisticsApprovedPlan approved, final java.time.Instant deadline) {
		final StatisticsApplyOptions options = new StatisticsApplyOptions(earlierRunId(), lockTimeout, deadline,
				approved);
		final DataSource dataSource = getDataSource();
		Connection connection = null;
		try {
			connection = dataSource.getConnection();
			this.statisticsResult = new StatisticsApplier(clock).apply(connection, this.getDialect(connection),
					policies, options, new FileStatisticsRecorder(files));
		} catch (final SQLException e) {
			throw new CommandException("Statistics maintenance could not be applied: " + e.getMessage(), e);
		} finally {
			release(dataSource, connection, null);
		}
		final StatisticsApplyResult result = statisticsResult;
		info("[" + MaintenanceKind.STATISTICS.sectionName() + "]" + System.lineSeparator() + summary(result));
		if (!result.isSuccessful()) {
			return "Statistics maintenance was not fully applied: " + result.results().stream()
					.filter(r -> r.status().isFailure()).map(r -> r.policyId() + "=" + r.status()).toList()
					+ (result.recordFailed() ? ", a record could not be written" : "") + "; see "
					+ files.getRunDirectory();
		}
		return null;
	}

	private static String summary(final StatisticsApplyResult result) {
		final StringBuilder builder = new StringBuilder();
		builder.append("Statistics maintenance run ").append(result.run().runId()).append(": ")
				.append(result.summary()).append('\n');
		for (final StatisticsItemResult item : result.results()) {
			if (item.status() == StatisticsItemResult.Status.NO_CHANGE
					|| item.status() == StatisticsItemResult.Status.EXCLUDED) {
				continue;
			}
			builder.append('[').append(item.status()).append("] ").append(item.policyId());
			if (item.item() != null) {
				builder.append(' ').append(item.item().measurement().key());
			} else if (item.table() != null) {
				builder.append(' ').append(item.table().schemaName()).append('.').append(item.table().tableName());
			}
			if (item.sqlState() != null) {
				builder.append(" SQLSTATE ").append(item.sqlState());
			}
			if (item.message() != null) {
				builder.append(": ").append(item.message());
			}
			builder.append('\n');
			if (item.executedSql() != null) {
				builder.append("  ").append(item.executedSql()).append('\n');
			}
		}
		return builder.toString();
	}

	private static String summary(final IndexApplyResult result) {
		final StringBuilder builder = new StringBuilder();
		builder.append("Index maintenance run ").append(result.run().runId()).append(": ").append(result.summary())
				.append('\n');
		for (final IndexItemResult item : FileIndexRecorder.notable(result.results())) {
			builder.append('[').append(item.status()).append("] ").append(item.policyId());
			if (item.item() != null) {
				builder.append(' ').append(item.item().measurement().key()).append(' ').append(item.item().action());
			} else if (item.table() != null) {
				builder.append(' ').append(item.table().schemaName()).append('.').append(item.table().tableName());
			}
			if (item.sqlState() != null) {
				builder.append(" SQLSTATE ").append(item.sqlState());
			}
			if (item.message() != null) {
				builder.append(": ").append(item.message());
			}
			builder.append('\n');
			if (item.executedSql() != null) {
				builder.append("  ").append(item.executedSql()).append('\n');
			}
		}
		return builder.toString();
	}

	private static String summary(final RowPurgeApplyResult result) {
		final StringBuilder builder = new StringBuilder();
		builder.append("Row purge run ").append(result.run().runId()).append(": deleted ").append(result.deletedRows())
				.append(" rows\n");
		for (final RowPurgeTableResult table : result.results()) {
			builder.append('[').append(table.status()).append("] ").append(table.policyId());
			if (table.table() != null) {
				builder.append(" (").append(table.table().schemaName()).append('.').append(table.table().tableName())
						.append(')');
			}
			if (table.deletedRows() > 0 || table.completedBatches() > 0) {
				builder.append(" deleted ").append(table.deletedRows()).append(" rows in ")
						.append(table.completedBatches()).append(" batches");
			}
			if (table.stopReason() != null) {
				builder.append(", stopped: ").append(table.stopReason());
			}
			if (table.failureKind() != null) {
				builder.append(' ').append(table.failureKind());
			}
			if (table.sqlState() != null) {
				builder.append(" SQLSTATE ").append(table.sqlState());
			}
			if (table.message() != null) {
				builder.append(": ").append(table.message());
			}
			if (table.recordFailed()) {
				builder.append(" (the result could not be recorded)");
			}
			builder.append('\n');
		}
		return builder.toString();
	}

	/**
	 * @return why the partitions failed, or {@code null}
	 */
	private String applyPartitions(final List<PartitionPolicy> policies, final MaintenanceRunFiles files,
			final PartitionApprovedPlan approved) {
		final PartitionApplyOptions options = new PartitionApplyOptions(null, lockTimeout, statementTimeout, null,
				approved, expiryActions(allowedOperations), maxClockSkew,
				allowedOperations.contains(MaintenanceOperation.PARTITION_DEFAULT_ROW_MOVE));
		final FileRunRecorder recorder = new FileRunRecorder(files);
		final DataSource dataSource = getDataSource();
		Connection connection = null;
		try {
			connection = dataSource.getConnection();
			final Dialect dialect = this.getDialect(connection);
			this.partitionResult = new PartitionApplier(clock).apply(connection, dataSource::getConnection, dialect,
					policies, options, (c, p) -> PartitionCatalogReader.read(c, dialect, p), recorder);
		} catch (final SQLException e) {
			throw new CommandException("Partition maintenance could not be applied: " + e.getMessage(), e);
		} finally {
			release(dataSource, connection, partitionResult == null ? null : partitionResult.connectionState());
		}
		final PartitionApplyResult result = partitionResult;
		info("[" + MaintenanceKind.PARTITIONS.sectionName() + "]" + System.lineSeparator() + summary(result));
		if (!result.isSuccessful()) {
			final Map<PartitionParentApplyResult.Status, Integer> summary = result.summary();
			return ("Partition maintenance was not fully applied: " + summary + ", expiry "
					+ result.results().stream().map(r -> r.policyId() + "=" + r.expiry().status()).toList()
					+ ", finish of pending detaches "
					+ result.results().stream().map(r -> r.policyId() + "=" + r.recovery().status()).toList()
					+ ", archive "
					+ result.results().stream().map(r -> r.policyId() + "=" + r.archive().status()).toList() + ", drop "
					+ result.results().stream().map(r -> r.policyId() + "=" + r.drop().status()).toList()
					+ (result.recordFailed() ? ", the end of the run could not be recorded" : "") + "; see "
					+ files.getRunDirectory());
		}
		return null;
	}

	/**
	 * @return the partition expiry actions allowed by the operations
	 */
	static Set<PartitionExpiry.Action> expiryActions(final Set<MaintenanceOperation> operations) {
		final Set<PartitionExpiry.Action> actions = EnumSet.noneOf(PartitionExpiry.Action.class);
		for (final MaintenanceOperation operation : operations) {
			switch (operation) {
			case PARTITION_DETACH -> actions.add(PartitionExpiry.Action.DETACH);
			case PARTITION_FINALIZE -> actions.add(PartitionExpiry.Action.FINALIZE);
			case PARTITION_DROP -> actions.add(PartitionExpiry.Action.DROP_PARTITION);
			case PARTITION_MOVE -> actions.add(PartitionExpiry.Action.MOVE);
			case DETACHED_TABLE_ARCHIVE -> actions.add(PartitionExpiry.Action.ARCHIVE);
			case DETACHED_TABLE_DROP -> actions.add(PartitionExpiry.Action.DROP);
			case PARTITION_DEFAULT_ROW_MOVE, ROW_DELETE, INDEX_REBUILD_OFFLINE, RUN_RECORD_DELETE -> {
				// not an expiry action
			}
			}
		}
		return actions;
	}

	/**
	 * Gives the connection back. A connection
	 * the apply discarded is not touched: it is closed already, or it may hold an
	 * open transaction that closing could commit. A failure to give the connection
	 * back is a warning; it does not hide the result.
	 */
	private void release(final DataSource dataSource, final Connection connection,
			final PartitionApplyResult.ConnectionState state) {
		final boolean discarded = state != null && state != PartitionApplyResult.ConnectionState.OPEN;
		if (connection != null && !discarded) {
			try {
				connection.close();
			} catch (final SQLException | RuntimeException e) {
				warn("The connection could not be closed: " + e.getMessage());
			}
		}
		if (state == PartitionApplyResult.ConnectionState.DISCARDED) {
			warn("The connection was discarded but could not be shown to be closed; it was left as it is");
		}
	}

	/** Closes the data source when asked, after the last kind. */
	private void closeDataSource() {
		if (isCloseDataSource()) {
			final DataSource dataSource = getDataSource();
			if (dataSource == null) {
				return;
			}
			try {
				getReleaseConnectionAndCloseDataSourceHandler().accept(dataSource, null);
			} catch (final SQLException | RuntimeException e) {
				warn("The data source could not be closed: " + e.getMessage());
			}
		}
	}

	/**
	 * @return why housekeeping failed, or {@code null}
	 */
	private String applyHousekeeping(final HousekeepingPolicy policy, final MaintenanceRunFiles files) {
		final HousekeepingPlanResult plan;
		try {
			plan = RunRecordHousekeeper.plan(files.getRunsDirectory(), policy, clock.instant());
		} catch (final java.io.IOException e) {
			throw new CommandException("Housekeeping could not be planned: " + e.getMessage(), e);
		}
		final boolean allowDelete = allowedOperations.contains(MaintenanceOperation.RUN_RECORD_DELETE);
		final HousekeepingApplyResult result = RunRecordHousekeeper.apply(files.getRunsDirectory(), plan, allowDelete);
		this.housekeepingResult = result;
		info("[" + MaintenanceKind.HOUSEKEEPING.sectionName() + "]" + System.lineSeparator()
				+ HousekeepingPlanReport.toApplyText(result));
		if (files.isStarted()) {
			try {
				files.updateRun(Map.of(MaintenanceKind.HOUSEKEEPING.sectionName(),
						HousekeepingPlanReport.toApplyMap(result)));
			} catch (final java.io.IOException e) {
				return "Housekeeping result could not be recorded: " + e.getMessage();
			}
		}
		if (!result.isSuccessful()) {
			return "Housekeeping could not delete run directories: " + result.failedDirectories();
		}
		return null;
	}

	/**
	 * @return directory of the records: the one set, or
	 *         {@code <baseDirectory>/maintenance/runs}
	 */
	public File runDirectory() {
		return MaintenanceRunDirectory.resolve(runDirectory, baseDirectory, policyFile);
	}

	private static boolean hasEnabledPolicies(final MaintenancePolicyFile.Policies policies,
			final MaintenanceKind kind) {
		return switch (kind) {
		case PARTITIONS -> !policies.partitions().isEmpty();
		case ROW_PURGE -> !policies.rowPurge().isEmpty();
		case INDEXES -> !policies.indexes().isEmpty();
		case HOUSEKEEPING -> policies.housekeeping() != null;
		case STATISTICS -> !policies.statistics().isEmpty();
		};
	}

	private Map<String, Object> buildSummaryOutput(final MaintenanceRunFiles files, final List<String> failures,
			final MaintenancePolicyFile.Policies policies) {
		final Map<String, Object> summary = new java.util.LinkedHashMap<>();
		summary.put("formatVersion", MaintenancePlanFile.FORMAT_VERSION);
		if (files.isStarted()) {
			summary.putAll(files.runSnapshot());
			summary.put("runDirectory", files.getRunDirectory().toAbsolutePath().normalize().toString());
		} else {
			summary.put("startedAt", clock.instant().toString());
			summary.put("status", failures.isEmpty() ? "FINISHED" : "FAILED");
			summary.put("successful", failures.isEmpty());
		}
		if (runLogFile != null) {
			summary.put("logFile", runLogFile.toAbsolutePath().normalize().toString());
		}
		if (housekeepingResult != null && !files.isStarted()) {
			summary.put(MaintenanceKind.HOUSEKEEPING.sectionName(),
					HousekeepingPlanReport.toApplyMap(housekeepingResult));
		}
		if (!policies.enabled()) {
			summary.put("disabled", true);
		}
		if (policies.hasDisabledPolicies()) {
			final Map<String, List<String>> disabledMap = new java.util.LinkedHashMap<>();
			for (final MaintenanceKind kind : MaintenanceKind.values()) {
				final List<String> ids = policies.disabledPolicies(kind);
				if (!ids.isEmpty()) {
					disabledMap.put(kind.sectionName(), ids);
				}
			}
			summary.put("disabledPolicies", disabledMap);
		}
		if (!notApproved.isEmpty()) {
			summary.put("notApproved", notApproved.stream().map(MaintenanceKind::sectionName).toList());
		}
		if (!failures.isEmpty()) {
			summary.put("failures", List.copyOf(failures));
		}
		final List<String> attentionReasons = collectAttentionReasons(failures);
		summary.put("attentionRequired", !attentionReasons.isEmpty());
		if (!attentionReasons.isEmpty()) {
			summary.put("attentionReasons", attentionReasons);
		}
		return summary;
	}

	private List<String> collectAttentionReasons(final List<String> failures) {
		final List<String> reasons = new java.util.ArrayList<>();
		if (!failures.isEmpty()) {
			reasons.add("failures: " + failures.size());
		}
		if (!notApproved.isEmpty()) {
			reasons.add("notApproved: " + notApproved.stream().map(MaintenanceKind::sectionName).toList());
		}
		if (partitionResult != null) {
			for (final PartitionParentApplyResult table : partitionResult.results()) {
				switch (table.status()) {
				case NOT_ALLOWED, DEFERRED_CONCURRENT, COMMIT_UNCERTAIN, NEEDS_REVIEW ->
					reasons.add("partitions:" + table.policyId() + "=" + table.status());
				default -> {
					// normal or already counted in failures
				}
				}
				if (table.expiry().deferredByLimit() > 0) {
					reasons.add("partitions:" + table.policyId() + ":expiry deferredByLimit="
							+ table.expiry().deferredByLimit());
				}
				if (table.archive().deferredByLimit() > 0) {
					reasons.add("partitions:" + table.policyId() + ":archive deferredByLimit="
							+ table.archive().deferredByLimit());
				}
				if (table.drop().deferredByLimit() > 0) {
					reasons.add("partitions:" + table.policyId() + ":drop deferredByLimit="
							+ table.drop().deferredByLimit());
				}
			}
		}
		if (rowPurgeResult != null) {
			for (final RowPurgeTableResult table : rowPurgeResult.results()) {
				switch (table.status()) {
				case NOT_ALLOWED, DEFERRED_CONCURRENT, DEFERRED_LOCKED, UNSUPPORTED, COMMIT_UNCERTAIN ->
					reasons.add("rowPurge:" + table.policyId() + "=" + table.status());
				default -> {
					// normal or already counted in failures
				}
				}
				if (table.deferredByLimit()) {
					reasons.add("rowPurge:" + table.policyId() + ":deferredByLimit(" + table.stopReason() + ")");
				}
			}
		}
		if (indexResult != null) {
			for (final IndexItemResult item : indexResult.results()) {
				switch (item.status()) {
				case NOT_ALLOWED, NOT_APPROVED, DEFERRED_CONCURRENT, DEFERRED_BUDGET, UNSUPPORTED ->
					reasons.add("indexes:" + item.policyId() + "=" + item.status());
				default -> {
					// normal or already counted in failures
				}
				}
			}
		}
		if (statisticsResult != null) {
			for (final StatisticsItemResult item : statisticsResult.results()) {
				switch (item.status()) {
				case NOT_APPROVED, DEFERRED_CONCURRENT, DEFERRED_BUDGET, UNSUPPORTED ->
					reasons.add("statistics:" + item.policyId() + "=" + item.status());
				default -> {
					// normal or already counted in failures
				}
				}
			}
		}
		if (housekeepingResult != null) {
			if (housekeepingResult.status() == HousekeepingApplyResult.Status.NOT_ALLOWED) {
				reasons.add("housekeeping=NOT_ALLOWED");
			}
			if (!housekeepingResult.problems().isEmpty()) {
				reasons.add("housekeeping:problems=" + housekeepingResult.problems().size());
			}
		}
		return reasons;
	}

	@Override
	protected void debug(final Object obj) {
		appendRunLog("DEBUG", obj == null ? null : obj.toString());
		super.debug(obj);
	}

	@Override
	protected void debug(final Object... args) {
		appendRunLog("DEBUG", joinArgs(args));
		super.debug(args);
	}

	@Override
	protected void info(final Object obj) {
		appendRunLog("INFO", obj == null ? null : obj.toString());
		super.info(obj);
	}

	@Override
	protected void info(final Object... args) {
		appendRunLog("INFO", joinArgs(args));
		super.info(args);
	}

	@Override
	protected void warn(final String message) {
		if (message == null) {
			return;
		}
		appendRunLog("WARN", message);
		logger.warn(message);
		super.info("[WARN] " + message);
	}

	@Override
	protected void error(final Object... args) {
		appendRunLog("ERROR", joinArgs(args));
		super.error(args);
	}

	@Override
	protected void error(final Throwable t, final Object... args) {
		final StringBuilder message = new StringBuilder();
		final String text = joinArgs(args);
		if (text != null && !text.isEmpty()) {
			message.append(text);
		}
		if (t != null) {
			if (!message.isEmpty()) {
				message.append(": ");
			}
			message.append(t.getClass().getName());
			if (t.getMessage() != null) {
				message.append(": ").append(t.getMessage());
			}
		}
		appendRunLog("ERROR", message.toString());
		super.error(t, args);
	}

	private void appendRunLog(final String level, final String message) {
		if (runLog == null || message == null) {
			return;
		}
		final String timestamp = clock.instant().toString();
		final String normalized = message.replace("\r\n", "\n").replace('\r', '\n');
		final String[] lines = normalized.split("\n", -1);
		int end = lines.length;
		while (end > 1 && lines[end - 1].isEmpty()) {
			end--;
		}
		for (int i = 0; i < end; i++) {
			runLog.append('[').append(timestamp).append("] [").append(level).append("] ").append(lines[i])
					.append('\n');
		}
	}

	private static String joinArgs(final Object... args) {
		if (args == null || args.length == 0) {
			return "";
		}
		final StringBuilder builder = new StringBuilder();
		for (final Object arg : args) {
			if (arg instanceof java.time.LocalDateTime localDateTime) {
				builder.append(dev.sqlapp.util.JavaTimeUtils.format(localDateTime, "yyyy-MM-dd HH:mm:ss"));
			} else if (arg != null) {
				builder.append(arg);
			}
		}
		return builder.toString();
	}

	private static void retirement(final StringBuilder builder, final String kind, final PartitionExpiryResult retire) {
		if (retire.status() == PartitionExpiryResult.Status.NONE) {
			return;
		}
		builder.append("  ").append(kind).append(" [").append(retire.status()).append(']');
		if (retire.failureKind() != null) {
			builder.append(' ').append(retire.failureKind());
		}
		if (retire.sqlState() != null) {
			builder.append(" SQLSTATE ").append(retire.sqlState());
		}
		if (retire.message() != null) {
			builder.append(": ").append(retire.message());
		}
		builder.append('\n');
		retire.executedSql().forEach(sql -> builder.append("    ").append(sql).append('\n'));
		if (retire.deferredByLimit() > 0) {
			builder.append("  detached tables left for later runs (").append(kind).append("): ")
					.append(retire.deferredByLimit()).append('\n');
		}
	}

	private static String summary(final PartitionApplyResult result) {
		final StringBuilder builder = new StringBuilder();
		builder.append("Partition maintenance run ").append(result.run().runId()).append(" at ")
				.append(result.run().baseTime()).append('\n');
		for (final PartitionParentApplyResult table : result.results()) {
			builder.append('[').append(table.status()).append("] ").append(table.policyId());
			if (table.tableName() != null) {
				builder.append(" (").append(table.schemaName()).append('.').append(table.tableName()).append(')');
			}
			if (table.failureKind() != null) {
				builder.append(' ').append(table.failureKind());
			}
			if (table.sqlState() != null) {
				builder.append(" SQLSTATE ").append(table.sqlState());
			}
			if (table.message() != null) {
				builder.append(": ").append(table.message());
			}
			if (table.recordFailed()) {
				builder.append(" (the result could not be recorded)");
			}
			builder.append('\n');
			table.movedRows().forEach((partition, rows) -> builder.append("  moved ").append(rows)
					.append(" rows from the default partition into ").append(partition).append('\n'));
			final PartitionExpiryResult recovery = table.recovery();
			if (recovery.status() != PartitionExpiryResult.Status.NONE) {
				builder.append("  finish of a pending detach [").append(recovery.status()).append(']');
				if (recovery.message() != null) {
					builder.append(": ").append(recovery.message());
				}
				builder.append('\n');
				recovery.executedSql().forEach(sql -> builder.append("    ").append(sql).append('\n'));
			}
			table.executedSql().forEach(sql -> builder.append("  ").append(sql).append('\n'));
			final PartitionExpiryResult expiry = table.expiry();
			if (expiry.status() != PartitionExpiryResult.Status.NONE) {
				builder.append("  expiry [").append(expiry.status()).append(']');
				if (expiry.failureKind() != null) {
					builder.append(' ').append(expiry.failureKind());
				}
				if (expiry.sqlState() != null) {
					builder.append(" SQLSTATE ").append(expiry.sqlState());
				}
				if (expiry.message() != null) {
					builder.append(": ").append(expiry.message());
				}
				builder.append('\n');
				expiry.executedSql().forEach(sql -> builder.append("    ").append(sql).append('\n'));
			}
			if (expiry.deferredByLimit() > 0) {
				builder.append("  expired partitions left for later runs: ").append(expiry.deferredByLimit())
						.append('\n');
			}
			retirement(builder, "archive", table.archive());
			retirement(builder, "drop", table.drop());
		}
		return builder.toString();
	}
}
